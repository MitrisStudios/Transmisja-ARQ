package arq;

import channel.BscChannel;
import channel.Channel;
import frame.FileSplitter;
import frame.Frame;

import Detection.ErrorDetector;
import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;

/*
  Protokół ARQ Selective Repeat (okno 4 po obu stronach, numery 3-bitowe 0..7).

  Różnica względem Go-Back-N w jednym zdaniu: po błędzie powtarzana jest TYLKO zepsuta
  ramka, a nie ona i wszystkie po niej - bo odbiorca przechowuje ramki, które przyszły
  poza kolejnością, zamiast je wyrzucać.

  NADAWCA:  okno 4 ramek (indeksy w pliku: base .. base+3).
            - każda ramka ma WŁASNY timer i WŁASNE potwierdzenie,
            - ACK s potwierdza tylko ramkę o numerze s (nie skumulowany!),
            - początek okna (base) przesuwa się, gdy najstarsza ramka jest potwierdzona,
              i od razu przeskakuje przez wszystkie potwierdzone wcześniej,
            - timeout ramki -> wysyła ponownie TYLKO tę ramkę,
            - powtórki mają pierwszeństwo przed nowymi ramkami.

  ODBIORCA: też ma okno 4 (indeksy rcvBase .. rcvBase+3, rcvBase = pierwsza brakująca ramka).
            - ramka uszkodzona                     -> NACK (informacyjnie; nadawca i tak czeka na timeout),
            - numer w oknie odbiorcy               -> zapisuje do BUFORA (jeśli jeszcze jej nie ma), ACK s;
                                                      jeśli to ramka rcvBase - oddaje do pliku ją i wszystkie
                                                      kolejne z bufora, okno przesuwa się,
            - numer z poprzedniego okna (rcvBase-4 .. rcvBase-1) = duplikat (zgubił się ACK)
                                                   -> nie zapisuje, ale ACK s ponownie
                                                      (bez tego nadawca nigdy nie przesunąłby okna),
            - cokolwiek innego                     -> wyrzuca, NACK.

  DLACZEGO OKNO 4 (= połowa z 8 numerów):
    odbiorca przesuwa okno, zanim nadawca dostanie ACK-i. Jeśli okno ma 4 ramki, to po przyjęciu
    #0..#3 odbiorca czeka na numery 4,5,6,7, a nadawca może jeszcze powtarzać stare 0,1,2,3
    (jeśli zgubiły się ACK-i). Te zbiory się nie pokrywają, więc odbiorca zawsze odróżni duplikat
    od nowej ramki. Przy oknie 5 nowe okno odbiorcy (5,6,7,0,1) zawierałoby stare 0 i 1
    - duplikat zostałby przyjęty jako nowa ramka. Ogólnie: okno SR <= modulo / 2.

  KOSZT MAŁEGO OKNA:
    przy D = 1000 odpowiedź na ramkę przychodzi 464 + 2040 = 2504 po rozpoczęciu jej wysyłania,
    a 4 ramki trwają tylko 4 * 464 = 1856. Nadawca wysyła 4 ramki i stoi 648 czasów bitu,
    czekając na pierwszy ACK. Bez błędów: przepustowość ~0.66 (GBN z oknem 7: ~0.88).
    SR zyskuje dopiero przy błędach, bo powtarza 1 ramkę zamiast do 7.

  CZAS i budowa symulacji - jak w GoBackN (opis tam): zegar nadawcy now, odbiorca obsługiwany
  od razu przy wysłaniu ramki, odpowiedzi czekają w kolejce na swój czas dotarcia,
  timeout ramki = chwila, w której doszłaby odpowiedź na nią (D + nACK + D po końcu wysyłania).

  LICZNIKI - te same pola SimulationStats co w Stop-and-Wait i Go-Back-N:
    retransmissions  - wysłania ramki, która była już wysłana,
    detectedErrors   - ramki DATA odrzucone przez kod / kontrolę nagłówka,
    undetectedErrors - ramki przyjęte do bufora, choć różnią się od ramki, którą odbiorca
                       powinien dostać pod tym numerem,
    lostFrames       - ramki potwierdzone u nadawcy, których odbiorca nie ma
                       (tylko przy niewykrytym błędzie w ACK).

  Jak użyć:
    SelectiveRepeat arq = new SelectiveRepeat(new BscChannel(0.001, 1), new BscChannel(0.001, 2), new Crc8Detector());
    SimulationStats s = arq.transmit(plik);
    boolean ok = arq.isFileCorrect(plik);
*/
public class SelectiveRepeat implements ArqProtocol {
    public static final int MODULO = 8;                        // numery 3-bitowe: 0..7
    public static final int DEFAULT_WINDOW_SIZE = MODULO / 2;  // 4 - największe poprawne okno

    private final Channel forwardChannel;   // nadawca -> odbiorca (DATA)
    private final Channel backwardChannel;  // odbiorca -> nadawca (ACK/NACK)
    private final ErrorDetector detector;
    private final int windowSize;           // okno nadawcy i odbiorcy
    private final int maxAttempts;          // limit wysłań jednej ramki
    private final long propagationDelay;    // opóźnienie propagacji w jedną stronę, w czasach bitu
    private boolean verbose = false;

    // Wyniki spoza SimulationStats (ostatnie wywołanie transmit)
    private int detectedByHeader;
    private boolean completed;
    private byte[] receivedData;

    // Odpowiedź odbiorcy w drodze do nadawcy: dotrze w chwili time; answer == null -> uszkodzona
    private record PendingReply(long time, Frame answer) {}

    // Domyślne parametry - ten konstruktor pasuje do ArqProtocol.Factory (SelectiveRepeat::new)
    public SelectiveRepeat(Channel forwardChannel, Channel backwardChannel, ErrorDetector detector) {
        this(forwardChannel, backwardChannel, detector, DEFAULT_WINDOW_SIZE, DEFAULT_MAX_ATTEMPTS, DEFAULT_PROPAGATION_DELAY);
    }

    public SelectiveRepeat(Channel forwardChannel, Channel backwardChannel, ErrorDetector detector, int windowSize) {
        this(forwardChannel, backwardChannel, detector, windowSize, DEFAULT_MAX_ATTEMPTS, DEFAULT_PROPAGATION_DELAY);
    }

    public SelectiveRepeat(Channel forwardChannel, Channel backwardChannel, ErrorDetector detector,
                           int windowSize, int maxAttempts, long propagationDelay) {
        if (forwardChannel == null || backwardChannel == null || detector == null) {
            throw new IllegalArgumentException("Kanały i detektor nie mogą być null.");
        }
        if (windowSize < 1 || windowSize > MODULO / 2) {
            throw new IllegalArgumentException("Okno Selective Repeat musi być w zakresie 1.." + (MODULO / 2)
                    + " (połowa z " + MODULO + " numerów), podano: " + windowSize);
        }
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("Limit prób musi być >= 1.");
        }
        if (propagationDelay < 0) {
            throw new IllegalArgumentException("Opóźnienie propagacji nie może być ujemne.");
        }
        this.forwardChannel = forwardChannel;
        this.backwardChannel = backwardChannel;
        this.detector = detector;
        this.windowSize = windowSize;
        this.maxAttempts = maxAttempts;
        this.propagationDelay = propagationDelay;
    }

    @Override
    public String getName() {
        return "Selective Repeat";
    }

    public void setVerbose(boolean verbose) {
        this.verbose = verbose;
    }

    @Override
    public SimulationStats transmit(byte[] data) {
        resetCounters();
        SimulationStats stats = new SimulationStats();
        stats.protocol = getName();
        stats.detector = detector.getName();
        if (forwardChannel instanceof BscChannel bsc) {
            stats.p = bsc.getP();
        }

        List<Frame> frames = FileSplitter.split(data, MODULO);
        int n = frames.size();
        byte[][] frameBytes = new byte[n][];
        for (int i = 0; i < n; i++) {
            frameBytes[i] = frames.get(i).toBytes(detector);
        }
        long ackBitsLen = new Frame(Frame.ACK, 0, null).toBytes(detector).length * 8L;
        long timeout = propagationDelay + ackBitsLen + propagationDelay;   // od końca wysłania ramki

        // Stan nadawcy
        int base = 0;                         // najstarsza niepotwierdzona ramka
        int next = 0;                         // następna NOWA ramka do wysłania
        boolean[] acked = new boolean[n];
        int[] attempts = new int[n];
        long[] lastSendEnd = new long[n];     // koniec ostatniego wysłania ramki (start jej timera)
        long now = 0;
        long endTime = 0;
        ArrayDeque<PendingReply> replies = new ArrayDeque<>();

        // Stan odbiorcy
        int rcvBase = 0;                      // pierwsza ramka, której odbiorca jeszcze nie ma
        byte[][] buffer = new byte[n][];      // przyjęte ramki (dane), czekające na oddanie do pliku
        boolean[] have = new boolean[n];      // czy odbiorca ma już ramkę o danym indeksie
        long backwardFree = 0;
        ByteArrayOutputStream receiverFile = new ByteArrayOutputStream();

        completed = true;
        while (base < n) {
            // ---- 1. NADAWCA: odpowiedzi, które już doszły ----
            while (!replies.isEmpty() && replies.peek().time() <= now && base < n) {
                PendingReply r = replies.poll();
                int oldBase = base;
                int k = handleReply(r, base, next, stats);
                if (k >= 0) {
                    acked[k] = true;
                    while (base < n && acked[base]) base++;
                    log(r.time(), "  nadawca: ACK " + r.answer().seqNum + " -> potwierdzona #" + k
                            + (base == n ? ", koniec" : base > oldBase ? ", okno #" + base + "..#"
                            + (Math.min(base + windowSize, n) - 1) : " (czekam na #" + base + ")"));
                }
                if (base == n) endTime = r.time();
            }
            if (base >= n) break;

            // ---- 2. NADAWCA: ramka, której timer minął najwcześniej (powtórka ma pierwszeństwo) ----
            int toSend = -1;
            long earliest = Long.MAX_VALUE;
            for (int k = base; k < next; k++) {
                long deadline = lastSendEnd[k] + timeout;
                if (!acked[k] && deadline <= now && deadline < earliest) {
                    earliest = deadline;
                    toSend = k;
                }
            }
            if (toSend >= 0) {
                log(earliest, "TIMEOUT ramki #" + toSend + " (seq " + frames.get(toSend).seqNum + ") -> powtarzam tylko ją");
            } else if (next < n && next < base + windowSize) {
                toSend = next++;               // nowa ramka
            }

            // ---- 3. NADAWCA -> kanał -> ODBIORCA ----
            if (toSend >= 0) {
                int i = toSend;
                if (++attempts[i] > maxAttempts) {
                    log(now, "Przekroczono limit " + maxAttempts + " wysłań ramki #" + i + " - przerywam transmisję.");
                    completed = false;
                    break;
                }
                byte[] sent = frameBytes[i];
                long bits = sent.length * 8L;
                stats.framesSent++;
                if (attempts[i] > 1) stats.retransmissions++;
                stats.totalBits += bits;
                long start = now;
                now += bits;
                lastSendEnd[i] = now;
                byte[] received = forwardChannel.transmit(sent);

                // ---- ODBIORCA (ramka dociera w chwili arrival) ----
                long arrival = now + propagationDelay;
                Frame.Status status = Frame.check(received, detector);
                Frame got = Frame.fromBytes(received, detector);
                int baseSeq = rcvBase % MODULO;
                Frame reply;
                String what;
                if (got == null || got.type != Frame.DATA) {
                    stats.detectedErrors++;
                    if (status == Frame.Status.INVALID_HEADER) detectedByHeader++;
                    reply = new Frame(Frame.NACK, baseSeq, null);
                    what = "uszkodzona (" + (status == Frame.Status.INVALID_HEADER ? "nagłówek" : "kod") + ") -> NACK " + baseSeq;
                } else {
                    int offset = Math.floorMod(got.seqNum - baseSeq, MODULO);   // odległość od początku okna odbiorcy
                    if (got.seqNum < MODULO && offset < windowSize) {
                        int a = rcvBase + offset;                                // indeks ramki w pliku
                        if (a < n && have[a]) {
                            what = "seq " + got.seqNum + " już jest w buforze -> ACK " + got.seqNum;
                        } else {
                            boolean correct = a < n && Arrays.equals(received, frameBytes[a]);
                            if (correct) {
                                stats.usefulBits += got.dataLen * 8L;
                            } else {
                                stats.undetectedErrors++;
                            }
                            if (a < n) {
                                have[a] = true;
                                buffer[a] = got.getUsefulData();
                            }
                            // Oddanie do pliku wszystkiego, co jest po kolei od początku okna
                            int before = rcvBase;
                            while (rcvBase < n && have[rcvBase]) {
                                receiverFile.writeBytes(buffer[rcvBase]);
                                buffer[rcvBase] = null;
                                rcvBase++;
                            }
                            what = (offset == 0 ? "przyjęta" : "przyjęta do bufora (brakuje #" + rcvBase + ")")
                                    + (correct ? "" : " (NIEWYKRYTY BŁĄD!)")
                                    + (rcvBase - before > 1 ? ", oddaję do pliku #" + before + "..#" + (rcvBase - 1) : "")
                                    + " -> ACK " + got.seqNum;
                        }
                        reply = new Frame(Frame.ACK, got.seqNum, null);
                    } else if (got.seqNum < MODULO && offset >= MODULO - windowSize) {
                        // Numer z poprzedniego okna: ramka już oddana, zgubił się jej ACK
                        reply = new Frame(Frame.ACK, got.seqNum, null);
                        what = "seq " + got.seqNum + " to duplikat (już oddana), pomijam -> ACK " + got.seqNum;
                    } else {
                        reply = new Frame(Frame.NACK, baseSeq, null);
                        what = "seq " + got.seqNum + " spoza okna, wyrzucam -> NACK " + baseSeq;
                    }
                }
                log(start, "wysyłam #" + i + " (seq " + frames.get(i).seqNum + ")"
                        + (attempts[i] > 1 ? " [powtórka " + (attempts[i] - 1) + "]" : "")
                        + "   | odbiorca (t=" + arrival + "): " + what);

                // ---- ODBIORCA -> kanał zwrotny ----
                byte[] replyBytes = reply.toBytes(detector);
                long replyBits = replyBytes.length * 8L;
                stats.ackBits += replyBits;
                stats.totalBits += replyBits;
                long replyStart = Math.max(arrival, backwardFree);
                backwardFree = replyStart + replyBits;
                Frame answer = Frame.fromBytes(backwardChannel.transmit(replyBytes), detector);
                replies.add(new PendingReply(backwardFree + propagationDelay, answer));
                continue;
            }

            // ---- 4. Nic do wysłania: czekamy na najbliższy ACK albo timeout ----
            long wake = replies.isEmpty() ? Long.MAX_VALUE : replies.peek().time();
            for (int k = base; k < next; k++) {
                if (!acked[k]) wake = Math.min(wake, lastSendEnd[k] + timeout);
            }
            now = Math.max(now, wake);
        }

        stats.elapsedTime = completed ? endTime : now;
        // Ramki potwierdzone u nadawcy, których odbiorca nie ma (tylko przy niewykrytym błędzie ACK)
        int lost = 0;
        for (int k = 0; k < n; k++) {
            if (acked[k] && !have[k]) lost++;
        }
        stats.lostFrames = lost;
        receivedData = receiverFile.toByteArray();
        return stats;
    }

    /*
      NADAWCA: obsługa odpowiedzi. Zwraca indeks potwierdzonej ramki albo -1.
      ACK s potwierdza jedną ramkę: tę z okna nadawcy [base, base + okno), która ma numer s.
      W oknie są najwyżej 4 ramki, więc numer wskazuje ją jednoznacznie. Spóźnione
      duplikaty ACK (dla ramek sprzed base) nigdy nie trafiają w okno - dlatego okno <= modulo/2.
      NACK nic nie zmienia - powtórkę i tak uruchomi timer ramki.
    */
    private int handleReply(PendingReply r, int base, int next, SimulationStats stats) {
        Frame a = r.answer();
        if (a == null || a.type == Frame.DATA) {
            if (a == null) stats.corruptedAcks++;
            log(r.time(), "  nadawca: odpowiedź uszkodzona - ignoruję");
            return -1;
        }
        if (a.type == Frame.NACK) {
            log(r.time(), "  nadawca: NACK " + a.seqNum + " - czekam na timeout");
            return -1;
        }
        int limit = Math.min(base + windowSize, next);
        for (int k = base; k < limit; k++) {
            if (k % MODULO == a.seqNum) {
                return k;
            }
        }
        log(r.time(), "  nadawca: ACK " + a.seqNum + " - ramka już potwierdzona albo spoza okna, ignoruję");
        return -1;
    }

    @Override
    public boolean isFileCorrect(byte[] original) {
        return receivedData != null && Arrays.equals(receivedData, original);
    }

    private void resetCounters() {
        detectedByHeader = 0;
        completed = false;
        receivedData = null;
    }

    private void log(long time, String text) {
        if (verbose) System.out.printf("[t=%7d] %s%n", time, text);
    }

    public int getDetectedByHeader()  { return detectedByHeader; }
    @Override
    public boolean isCompleted()      { return completed; }
    public int getWindowSize()        { return windowSize; }
    public long getPropagationDelay() { return propagationDelay; }
    public byte[] getReceivedData()   { return receivedData == null ? null : receivedData.clone(); }
}
