package arq;

import channel.BscChannel;
import channel.Channel;
import frame.FileSplitter;
import frame.Frame;

import Detection.ErrorDetector;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.List;

/*
  Protokół ARQ Stop-and-Wait.

  NADAWCA:  wysyła ramkę DATA (seq 0/1) i czeka na odpowiedź.
            - poprawny ACK z numerem tej ramki  -> następna ramka,
            - cokolwiek innego (NACK, zepsuta odpowiedź, ACK z innym numerem)
              -> wysyła tę samą ramkę jeszcze raz (retransmisja).
            "Brak poprawnego ACK" = "minął timeout": nadawca dowiaduje się o porażce
            w chwili, w której doszłaby odpowiedź, i od razu wysyła ramkę ponownie.

  ODBIORCA: pamięta, którego numeru oczekuje (0 albo 1).
            - ramka uszkodzona (fromBytes == null) -> NACK,
            - ramka z oczekiwanym numerem          -> zapisuje dane, ACK, czeka na drugi numer,
            - ramka z innym numerem = DUPLIKAT (poprzedni ACK się zgubił)
              -> NIE zapisuje danych drugi raz, ale ODSYŁA ACK ponownie
                 (bez tego nadawca w nieskończoność wysyłałby tę samą ramkę).

  Ramki ACK/NACK przechodzą przez osobny kanał zwrotny i też mogą się zepsuć.

  CZAS (model wspólny dla protokołów, opis w ArqProtocol):
    jedna próba = wysłanie DATA + przelot D + wysłanie ACK/NACK + przelot D
    np. pełna ramka, CRC-8, D = 1000:  464 + 1000 + 40 + 1000 = 2504 czasów bitu.
    Przez cały ten czas nadawca czeka - nic innego nie wysyła. Bez błędów przepustowość
    = 424 / 2504 = 0.17, mimo że efektywność (bez czasu) = 424 / 504 = 0.84.
    To jest główna wada Stop-and-Wait, którą usuwają protokoły z oknem (Go-Back-N, SR).

  ROLA W PROJEKCIE:
    frame.FileSplitter  -> dzieli plik na ramki,
    frame.Frame         -> zamiana ramek na bajty i sprawdzanie ich po odebraniu,
    Detection.*         -> kod detekcyjny podany w konstruktorze (parzystość, CRC-8, ...),
    channel.*           -> dwa kanały podane w konstruktorze (dowolne: BSC, GE, ręczny, ...),
    SimulationStats     -> wynik transmit(): liczniki do eksperymentów i CSV.
  Implementuje ArqProtocol, więc eksperymenty mogą ją porównywać z Go-Back-N i Selective Repeat.
  Korzystają z niej: app.StopAndWaitExperiment (wiele przebiegów, statystyki),
  app.StopAndWaitDemo (jeden przebieg z logiem, setVerbose(true)) i eksperyment porównawczy.
  (Do etapu 2 klasa nazywała się ArqSystem.)

  Jak użyć:
    StopAndWait arq = new StopAndWait(new BscChannel(0.001, 1), new BscChannel(0.001, 2), new Crc8Detector());
    SimulationStats s = arq.transmit(plik);
    boolean ok = arq.isFileCorrect(plik);

  Przebieg transmit() dla jednej próby (oznaczony w kodzie komentarzami ---- ... ----):
    NADAWCA -> kanał w przód -> ODBIORCA (sprawdza, decyduje ACK/NACK)
            -> kanał zwrotny -> NADAWCA (następna ramka albo retransmisja)
*/
public class StopAndWait implements ArqProtocol {
    // DEFAULT_MAX_ATTEMPTS i DEFAULT_PROPAGATION_DELAY dziedziczone z ArqProtocol

    private final Channel forwardChannel;   // nadawca -> odbiorca (DATA)
    private final Channel backwardChannel;  // odbiorca -> nadawca (ACK/NACK)
    private final ErrorDetector detector;
    private final int maxAttempts;          // limit prób jednej ramki (żeby symulacja się nie zawiesiła)
    private final long propagationDelay;    // opóźnienie propagacji w jedną stronę, w czasach bitu
    private boolean verbose = false;        // wypisywanie przebiegu krok po kroku

    // Wszystkie uzgodnione liczniki trafiają do SimulationStats zwracanego przez transmit().
    // Tu zostaje tylko to, czego SimulationStats nie ma:
    private int detectedByHeader;    // ramki DATA, które kod przepuścił, a złapała kontrola nagłówka
    private boolean completed;       // czy cały plik został wysłany (bez przekroczenia limitu prób)
    private byte[] receivedData;     // plik złożony przez odbiorcę

    // Domyślne parametry - ten konstruktor pasuje do ArqProtocol.Factory (StopAndWait::new)
    public StopAndWait(Channel forwardChannel, Channel backwardChannel, ErrorDetector detector) {
        this(forwardChannel, backwardChannel, detector, DEFAULT_MAX_ATTEMPTS, DEFAULT_PROPAGATION_DELAY);
    }

    public StopAndWait(Channel forwardChannel, Channel backwardChannel, ErrorDetector detector, int maxAttempts) {
        this(forwardChannel, backwardChannel, detector, maxAttempts, DEFAULT_PROPAGATION_DELAY);
    }

    public StopAndWait(Channel forwardChannel, Channel backwardChannel, ErrorDetector detector,
                       int maxAttempts, long propagationDelay) {
        if (forwardChannel == null || backwardChannel == null || detector == null) {
            throw new IllegalArgumentException("Kanały i detektor nie mogą być null.");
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
        this.maxAttempts = maxAttempts;
        this.propagationDelay = propagationDelay;
    }

    @Override
    public String getName() {
        return "Stop-and-Wait";
    }

    public void setVerbose(boolean verbose) {
        this.verbose = verbose;
    }

    // Przesyła cały plik protokołem Stop-and-Wait i zwraca statystyki.
    @Override
    public SimulationStats transmit(byte[] data) {
        resetCounters();
        SimulationStats stats = new SimulationStats();
        stats.protocol = getName();
        stats.detector = detector.getName();
        if (forwardChannel instanceof BscChannel bsc) {
            stats.p = bsc.getP();      // przy innym kanale (np. ręcznym) p nie ma sensu - zostaje 0
        }
        List<Frame> frames = FileSplitter.split(data);

        // Stan odbiorcy
        int expectedSeq = 0;
        int deliveredFrames = 0;
        ByteArrayOutputStream receiverFile = new ByteArrayOutputStream();

        completed = true;
        frameLoop:
        for (int i = 0; i < frames.size(); i++) {
            Frame frame = frames.get(i);
            byte[] sent = frame.toBytes(detector);
            int deliveredBefore = deliveredFrames;   // do wykrycia zgubionej ramki
            log("Ramka " + i + " (seq " + frame.seqNum + ", " + frame.dataLen + " B danych)");

            for (int attempt = 1; ; attempt++) {
                if (attempt > maxAttempts) {
                    log("  Przekroczono limit " + maxAttempts + " prób - przerywam transmisję.");
                    completed = false;
                    break frameLoop;
                }

                // ---- NADAWCA -> kanał -> ODBIORCA ----
                stats.framesSent++;
                if (attempt > 1) stats.retransmissions++;
                stats.totalBits += sent.length * 8L;
                stats.elapsedTime += sent.length * 8L + propagationDelay;   // wysłanie DATA + przelot
                byte[] received = forwardChannel.transmit(sent);

                // ---- ODBIORCA ----
                Frame.Status status = Frame.check(received, detector);
                Frame got = Frame.fromBytes(received, detector);
                Frame reply;

                if (got == null || got.type != Frame.DATA) {
                    stats.detectedErrors++;
                    if (status == Frame.Status.INVALID_HEADER) detectedByHeader++;
                    reply = new Frame(Frame.NACK, expectedSeq, null);
                    log("  próba " + attempt + ": odbiorca - ramka uszkodzona ("
                            + (status == Frame.Status.INVALID_HEADER ? "nagłówek" : "kod") + ") -> NACK " + expectedSeq);
                } else if (got.seqNum == expectedSeq) {
                    // Nowa ramka: zapisujemy dane i potwierdzamy
                    receiverFile.writeBytes(got.getUsefulData());
                    deliveredFrames++;
                    boolean corrupted = !Arrays.equals(received, sent);
                    if (corrupted) {
                        stats.undetectedErrors++;      // przyjęta, choć zawartość różni się od wysłanej
                    } else {
                        stats.usefulBits += got.dataLen * 8L;
                    }
                    reply = new Frame(Frame.ACK, got.seqNum, null);
                    expectedSeq ^= 1;                  // 0 -> 1, 1 -> 0
                    log("  próba " + attempt + ": odbiorca - przyjęta" + (corrupted ? " (NIEWYKRYTY BŁĄD!)" : "")
                            + " -> ACK " + got.seqNum);
                } else {
                    // Duplikat: nie zapisujemy, ale potwierdzamy ponownie (poprzedni ACK się zgubił)
                    reply = new Frame(Frame.ACK, got.seqNum, null);
                    log("  próba " + attempt + ": odbiorca - duplikat seq " + got.seqNum + ", pomijam dane -> ACK " + got.seqNum);
                }

                // ---- ODBIORCA -> kanał zwrotny -> NADAWCA ----
                byte[] replyBytes = reply.toBytes(detector);
                stats.ackBits += replyBytes.length * 8L;
                stats.totalBits += replyBytes.length * 8L;
                stats.elapsedTime += replyBytes.length * 8L + propagationDelay;   // wysłanie ACK/NACK + przelot
                Frame answer = Frame.fromBytes(backwardChannel.transmit(replyBytes), detector);

                // ---- NADAWCA ----
                if (answer == null) {
                    stats.corruptedAcks++;
                    log("    nadawca - odpowiedź uszkodzona -> retransmisja");
                } else if (answer.type == Frame.ACK && answer.seqNum == frame.seqNum) {
                    log("    nadawca - ACK " + answer.seqNum + " -> następna ramka");
                    if (deliveredFrames == deliveredBefore) {
                        // Nadawca idzie dalej, choć odbiorca w czasie tej wymiany niczego nie przyjął
                        // (np. niewykryty błąd zamienił NACK w ACK)
                        stats.lostFrames++;
                        log("    UWAGA: odbiorca nie przyjął tej ramki - ramka zgubiona!");
                    }
                    break;
                } else {
                    log("    nadawca - " + (answer.type == Frame.NACK ? "NACK" : "ACK " + answer.seqNum
                            + " (zły numer)") + " -> retransmisja");
                }
            }
        }

        receivedData = receiverFile.toByteArray();
        return stats;
    }

    // Czy odbiorca złożył dokładnie ten plik, który był wysłany
    @Override
    public boolean isFileCorrect(byte[] original) {
        return receivedData != null && Arrays.equals(receivedData, original);
    }

    private void resetCounters() {
        detectedByHeader = 0;
        completed = false;
        receivedData = null;
    }

    private void log(String text) {
        if (verbose) System.out.println(text);
    }

    // Wyniki spoza SimulationStats (dotyczą ostatniego wywołania transmit)
    public int getDetectedByHeader() { return detectedByHeader; }
    @Override
    public boolean isCompleted()     { return completed; }
    public long getPropagationDelay() { return propagationDelay; }
    public byte[] getReceivedData()  { return receivedData == null ? null : receivedData.clone(); }
}
