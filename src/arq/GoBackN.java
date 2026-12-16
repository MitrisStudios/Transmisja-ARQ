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
  Protokół ARQ Go-Back-N (okno nadawcy 7, numery 3-bitowe 0..7).

  NADAWCA:  może mieć w drodze do 7 niepotwierdzonych ramek naraz - wysyła je jedna
            za drugą, bez czekania na ACK (w tym jest cała przewaga nad Stop-and-Wait).
            Pamięta dwie liczby (indeksy ramek w pliku, nie numery 0..7):
              base - najstarsza niepotwierdzona ramka (początek okna),
              next - następna ramka do wysłania.
            Wolno wysłać ramkę next, dopóki next < base + okno.
            - ACK/NACK z numerem r = "odbiorca ma wszystko przed r, czeka na r"
              -> okno przesuwa się do r (POTWIERDZENIE SKUMULOWANE: jeden ACK
                 potwierdza od razu wszystkie wcześniejsze ramki),
            - TIMEOUT ramki base (nie przyszło potwierdzenie, które by ją obejmowało)
              -> next = base: nadawca COFA SIĘ i wysyła od nowa base, base+1, ...
                 także te ramki, które odbiorca mógł dostać poprawnie. Stąd nazwa.

  ODBIORCA: okno 1 - przyjmuje TYLKO ramkę o numerze, na który czeka (expected).
            - ramka uszkodzona                         -> NACK expected,
            - ramka z numerem expected                 -> zapisuje dane, expected++, ACK expected,
            - inny numer (ramka po zgubionej / duplikat) -> wyrzuca ją, ACK expected
              (powtarza "wciąż czekam na expected"; nie buforuje - to robi dopiero Selective Repeat).
            Na każdą ramkę DATA odbiorca odsyła dokładnie jedną odpowiedź.

  DLACZEGO OKNO 7, A NIE 8 (przy numerach 0..7):
    przy oknie 8 nadawca wysyła ramki o numerach 0..7. Jeśli odbiorca przyjmie wszystkie,
    czeka na kolejne 0; jeśli zgubią się WSZYSTKIE ACK-i, nadawca po timeoucie wyśle
    stare 0 jeszcze raz - odbiorca nie odróżni tego od nowego 0 i przyjmie duplikat.
    Przy oknie <= modulo - 1 ta sytuacja jest niemożliwa.

  CZAS (model wspólny, opis w ArqProtocol), łącze dwukierunkowe (full-duplex):
    - nadawca wysyła ramki jedna za drugą: ramka n-bitowa zajmuje łącze przez n czasów bitu,
    - ramka dochodzi do odbiorcy D później, odbiorca od razu odsyła ACK/NACK
      (kanał zwrotny działa równolegle), ACK dochodzi do nadawcy po kolejnych nACK + D,
    - timeout = dokładnie czas, po którym doszłaby odpowiedź na ramkę (D + nACK + D od końca
      jej wysyłania) - tak samo jak w Stop-and-Wait, bez dodatkowego parametru,
    - koniec transmisji = chwila, w której nadawca dostaje potwierdzenie ostatniej ramki.
    Pełne ramki, CRC-8, D = 1000: odpowiedź na ramkę przychodzi 2504 po rozpoczęciu jej wysyłania,
    a 7 ramek trwa 7 * 464 = 3248 > 2504, więc bez błędów nadawca nigdy nie czeka - łącze
    pracuje bez przerw. Przepustowość dąży do 424 / 464 = 0.91 (S&W: 0.17).

  JAK DZIAŁA SYMULACJA (transmit):
    pętla po zdarzeniach nadawcy w kolejności czasu (zmienna now = zegar nadawcy):
      1. obsłuż ACK-i, które doszły do chwili now,
      2. jeśli minął timeout ramki base -> cofnij next do base,
      3. jeśli okno pozwala -> wyślij ramkę next (now += jej długość),
      4. w przeciwnym razie przeskocz now do najbliższego zdarzenia (ACK albo timeout).
    Ramki dochodzą do odbiorcy w kolejności wysyłania (kanał niczego nie przestawia),
    więc odbiorcę i kanał zwrotny obsługujemy od razu przy wysłaniu ramki, a gotową
    odpowiedź z czasem jej dotarcia odkładamy do kolejki - nadawca "zobaczy" ją dopiero,
    gdy zegar dojdzie do tego czasu. Kolejność wywołań kanałów = kolejność przesłań,
    więc ScriptedChannel.psuj(n, ...) psuje dokładnie n-te przesłanie.
    Jeśli ACK i timeout wypadną w czasie wysyłania ramki, nadawca obsłuży oba po jej
    zakończeniu (najpierw ACK) - nie przerywa ramki w połowie.

  LICZNIKI (te same pola SimulationStats co w Stop-and-Wait, żeby eksperyment porównawczy
  mógł je zestawić 1:1):
    framesSent       - każde wysłanie ramki DATA,
    retransmissions  - wysłania ramki, która już była kiedyś wysłana (w GBN po jednym błędzie
                       powtarza się nawet 7 ramek - to jest koszt, który ma wyjść w eksperymencie),
    detectedErrors   - ramki DATA odrzucone przez kod / kontrolę nagłówka
                       (ramki poprawne, ale spoza kolejności, NIE są błędami - są tylko wyrzucane),
    undetectedErrors - ramki przyjęte, choć różnią się od tego, co odbiorca powinien był dostać,
    corruptedAcks    - odpowiedzi odrzucone przez nadawcę,
    lostFrames       - ramki, które nadawca uznał za potwierdzone, a odbiorca ich nie przyjął
                       (może się zdarzyć tylko przy niewykrytym błędzie w ACK).

  Jak użyć:
    GoBackN arq = new GoBackN(new BscChannel(0.001, 1), new BscChannel(0.001, 2), new Crc8Detector());
    SimulationStats s = arq.transmit(plik);
    boolean ok = arq.isFileCorrect(plik);
*/
public class GoBackN implements ArqProtocol {
    public static final int MODULO = 8;                    // numery 3-bitowe: 0..7
    public static final int DEFAULT_WINDOW_SIZE = MODULO - 1;   // 7 - największe poprawne okno

    private final Channel forwardChannel;   // nadawca -> odbiorca (DATA)
    private final Channel backwardChannel;  // odbiorca -> nadawca (ACK/NACK)
    private final ErrorDetector detector;
    private final int windowSize;           // ile niepotwierdzonych ramek może być naraz w drodze
    private final int maxAttempts;          // limit wysłań jednej ramki (żeby symulacja się nie zawiesiła)
    private final long propagationDelay;    // opóźnienie propagacji w jedną stronę, w czasach bitu
    private boolean verbose = false;

    // Wyniki spoza SimulationStats (ostatnie wywołanie transmit)
    private int detectedByHeader;
    private boolean completed;
    private byte[] receivedData;

    // Odpowiedź odbiorcy w drodze do nadawcy: dotrze w chwili time; answer == null -> uszkodzona
    private record PendingReply(long time, Frame answer) {}

    // Domyślne parametry - ten konstruktor pasuje do ArqProtocol.Factory (GoBackN::new)
    public GoBackN(Channel forwardChannel, Channel backwardChannel, ErrorDetector detector) {
        this(forwardChannel, backwardChannel, detector, DEFAULT_WINDOW_SIZE, DEFAULT_MAX_ATTEMPTS, DEFAULT_PROPAGATION_DELAY);
    }

    public GoBackN(Channel forwardChannel, Channel backwardChannel, ErrorDetector detector, int windowSize) {
        this(forwardChannel, backwardChannel, detector, windowSize, DEFAULT_MAX_ATTEMPTS, DEFAULT_PROPAGATION_DELAY);
    }

    public GoBackN(Channel forwardChannel, Channel backwardChannel, ErrorDetector detector,
                   int windowSize, int maxAttempts, long propagationDelay) {
        if (forwardChannel == null || backwardChannel == null || detector == null) {
            throw new IllegalArgumentException("Kanały i detektor nie mogą być null.");
        }
        if (windowSize < 1 || windowSize > MODULO - 1) {
            throw new IllegalArgumentException("Okno Go-Back-N musi być w zakresie 1.." + (MODULO - 1)
                    + " (przy numerach 0.." + (MODULO - 1) + "), podano: " + windowSize);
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
        return "Go-Back-N";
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
        byte[][] frameBytes = new byte[n][];             // bajty każdej ramki (liczone raz)
        for (int i = 0; i < n; i++) {
            frameBytes[i] = frames.get(i).toBytes(detector);
        }
        long ackBitsLen = new Frame(Frame.ACK, 0, null).toBytes(detector).length * 8L;
        long timeout = propagationDelay + ackBitsLen + propagationDelay;   // od końca wysłania ramki

        // Stan nadawcy
        int base = 0;                         // najstarsza niepotwierdzona ramka
        int next = 0;                         // następna do wysłania
        int highestSent = 0;                  // ile różnych ramek (od początku) wysłano choć raz
        int[] attempts = new int[n];          // ile razy wysłano każdą ramkę
        long[] lastSendEnd = new long[n];     // kiedy skończyło się ostatnie wysłanie ramki
        long now = 0;                         // zegar nadawcy
        long endTime = 0;
        ArrayDeque<PendingReply> replies = new ArrayDeque<>();   // odpowiedzi w drodze (rosnący czas)

        // Stan odbiorcy
        int delivered = 0;                    // ile ramek przyjął = indeks ramki, na którą czeka
        long backwardFree = 0;                // kiedy kanał zwrotny skończy wysyłać poprzednią odpowiedź
        ByteArrayOutputStream receiverFile = new ByteArrayOutputStream();

        completed = true;
        while (base < n) {
            // ---- 1. NADAWCA: odpowiedzi, które już doszły ----
            while (!replies.isEmpty() && replies.peek().time() <= now && base < n) {
                PendingReply r = replies.poll();
                base = handleReply(r, base, highestSent, n, stats);
                if (next < base) next = base;   // ACK mógł potwierdzić ramki, które po cofnięciu jeszcze czekały na ponowne wysłanie
                if (base == n) endTime = r.time();
            }
            if (base >= n) break;

            // ---- 2. NADAWCA: timeout najstarszej ramki ----
            if (next > base && lastSendEnd[base] + timeout <= now) {
                log(lastSendEnd[base] + timeout, "TIMEOUT ramki #" + base + " (seq " + frames.get(base).seqNum
                        + ") -> cofam się, wysyłam od nowa #" + base + (next - 1 > base ? "..#" + (next - 1) : ""));
                next = base;
            }

            // ---- 3. NADAWCA -> kanał -> ODBIORCA: wysłanie ramki, jeśli okno pozwala ----
            if (next < n && next < base + windowSize) {
                int i = next;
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
                next++;
                highestSent = Math.max(highestSent, next);
                byte[] received = forwardChannel.transmit(sent);

                // ---- ODBIORCA (ramka dociera w chwili arrival) ----
                long arrival = now + propagationDelay;
                Frame.Status status = Frame.check(received, detector);
                Frame got = Frame.fromBytes(received, detector);
                int expectedSeq = delivered % MODULO;
                Frame reply;
                String what;
                if (got == null || got.type != Frame.DATA) {
                    stats.detectedErrors++;
                    if (status == Frame.Status.INVALID_HEADER) detectedByHeader++;
                    reply = new Frame(Frame.NACK, expectedSeq, null);
                    what = "uszkodzona (" + (status == Frame.Status.INVALID_HEADER ? "nagłówek" : "kod") + ") -> NACK " + expectedSeq;
                } else if (got.seqNum == expectedSeq) {
                    // Porównujemy z ramką, którą odbiorca POWINIEN był dostać (#delivered)
                    boolean correct = delivered < n && Arrays.equals(received, frameBytes[delivered]);
                    receiverFile.writeBytes(got.getUsefulData());
                    delivered++;
                    if (correct) {
                        stats.usefulBits += got.dataLen * 8L;
                    } else {
                        stats.undetectedErrors++;
                    }
                    reply = new Frame(Frame.ACK, delivered % MODULO, null);
                    what = "przyjęta" + (correct ? "" : " (NIEWYKRYTY BŁĄD!)") + " -> ACK " + reply.seqNum;
                } else {
                    reply = new Frame(Frame.ACK, expectedSeq, null);
                    what = "seq " + got.seqNum + " - czekam na seq " + expectedSeq + ", wyrzucam -> ACK " + expectedSeq;
                }
                log(start, "wysyłam #" + i + " (seq " + frames.get(i).seqNum + ")"
                        + (attempts[i] > 1 ? " [powtórka " + (attempts[i] - 1) + "]" : "")
                        + "   | odbiorca (t=" + arrival + "): " + what);

                // ---- ODBIORCA -> kanał zwrotny (odpowiedź dotrze do nadawcy później) ----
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

            // ---- 4. Okno pełne (albo wszystko wysłane): czekamy na najbliższe zdarzenie ----
            long deadline = lastSendEnd[base] + timeout;     // next > base, więc ramka base jest w drodze
            long wake = replies.isEmpty() ? deadline : Math.min(replies.peek().time(), deadline);
            now = Math.max(now, wake);
        }

        stats.elapsedTime = completed ? endTime : now;
        // Ramki "potwierdzone" u nadawcy, których odbiorca nie przyjął (tylko przy niewykrytym błędzie ACK)
        stats.lostFrames = Math.max(0, base - delivered);
        receivedData = receiverFile.toByteArray();
        return stats;
    }

    /*
      NADAWCA: obsługa odpowiedzi. Zwraca nowe base.
      ACK i NACK z numerem r znaczą to samo: "mam wszystko przed r, czekam na r".
      Szukamy ramki k z przedziału [base, base + okno] (ale nie dalej niż wysłane), dla której
      k mod 8 == r. W tym przedziale jest najwyżej 8 ramek, więc numer wskazuje ją jednoznacznie.
      Odpowiedzi przychodzą w kolejności wysłania, a odbiorca tylko zwiększa expected, więc
      poprawna odpowiedź nigdy nie wskazuje ramki sprzed base.
    */
    private int handleReply(PendingReply r, int base, int highestSent, int n, SimulationStats stats) {
        Frame a = r.answer();
        if (a == null || a.type == Frame.DATA) {
            if (a == null) stats.corruptedAcks++;
            log(r.time(), "  nadawca: odpowiedź uszkodzona - ignoruję");
            return base;
        }
        String name = (a.type == Frame.ACK ? "ACK " : "NACK ") + a.seqNum;
        int limit = Math.min(base + windowSize, highestSent);
        for (int k = base; k <= limit; k++) {
            if (k % MODULO == a.seqNum) {
                if (k > base) {
                    log(r.time(), "  nadawca: " + name + " -> potwierdzone #" + base + (k - 1 > base ? "..#" + (k - 1) : "")
                            + (k < n ? ", okno #" + k + "..#" + (Math.min(k + windowSize, n) - 1) : ", koniec"));
                } else {
                    log(r.time(), "  nadawca: " + name + " -> nic nowego (odbiorca czeka na #" + base + ")");
                }
                return k;
            }
        }
        log(r.time(), "  nadawca: " + name + " - numer spoza okna, ignoruję");
        return base;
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
