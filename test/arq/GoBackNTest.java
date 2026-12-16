package arq;

import Detection.Crc8Detector;
import Detection.ErrorDetector;
import channel.BscChannel;
import channel.ScriptedChannel;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/*
  Testy jednostkowe protokołu Go-Back-N.

  Błędy wstrzykujemy kanałem ScriptedChannel: psuj(n, bity) odwraca podane bity
  w n-tym przesłaniu (liczonym od 1) - dzięki temu każdy scenariusz jest powtarzalny
  i wiemy dokładnie, która ramka / które potwierdzenie się zepsuło.

  Wartości oczekiwane wynikają z modelu czasu (CRC-8, D = 1000):
    pełna ramka DATA = 4 + 53 + 1 = 58 B = 464 bity,
    ACK/NACK         = 4 + 1      = 5 B  = 40 bitów,
    odpowiedź na ramkę dochodzi do nadawcy 1000 + 40 + 1000 = 2040 po końcu jej wysyłania
    (i dokładnie wtedy mija timeout tej ramki).
*/
public class GoBackNTest {

    private static final int DATA_BITS = 464;          // pełna ramka z CRC-8
    private static final int REPLY_DELAY = 2040;       // D + ACK + D
    private static final ErrorDetector CRC8 = new Crc8Detector();

    // Plik z losową zawartością (stałe ziarno - zawsze ten sam)
    private static byte[] file(int length) {
        byte[] data = new byte[length];
        new Random(1).nextBytes(data);
        return data;
    }

    private static GoBackN clean() {
        return new GoBackN(new ScriptedChannel(), new ScriptedChannel(), CRC8);
    }

    // ---------------------------------------------------------------- bez błędów

    @Test
    void shouldDeliverFileWithoutRetransmissionsWhenChannelIsClean() {
        byte[] data = file(53 * 100);                  // 100 pełnych ramek, numery 0..7 zawijają się 12 razy
        GoBackN gbn = clean();

        SimulationStats s = gbn.transmit(data);

        assertTrue(gbn.isCompleted());
        assertTrue(gbn.isFileCorrect(data));
        assertEquals(100, s.framesSent);
        assertEquals(0, s.retransmissions);
        assertEquals(0, s.detectedErrors);
        assertEquals(0, s.undetectedErrors);
        assertEquals(0, s.corruptedAcks);
        assertEquals(0, s.lostFrames);
        assertEquals(100 * 53 * 8L, s.usefulBits);
        assertEquals(100 * 40L, s.ackBits);             // jedna odpowiedź na każdą ramkę
    }

    @Test
    void shouldSendContinuouslyWhenWindowCoversRoundTrip() {
        // Okno 7 * 464 = 3248 > 464 + 2040 = 2504, więc nadawca nigdy nie czeka:
        // czas = wszystkie ramki jedna za drugą + oczekiwanie na ostatni ACK
        GoBackN gbn = clean();

        SimulationStats s = gbn.transmit(file(53 * 100));

        assertEquals(100L * DATA_BITS + REPLY_DELAY, s.elapsedTime);
        assertEquals(42400.0 / 48440.0, s.throughput(), 1e-9);
    }

    @Test
    void shouldHandleShortLastFrameAndFileSmallerThanWindow() {
        // 100 B = ramka 53 B (464 bity) + ramka 47 B ((4 + 47 + 1) * 8 = 416 bitów)
        byte[] data = file(100);
        GoBackN gbn = clean();

        SimulationStats s = gbn.transmit(data);

        assertTrue(gbn.isFileCorrect(data));
        assertEquals(2, s.framesSent);
        assertEquals(464 + 416 + REPLY_DELAY, s.elapsedTime);
    }

    @Test
    void shouldHandleEmptyFile() {
        GoBackN gbn = clean();

        SimulationStats s = gbn.transmit(new byte[0]);

        assertTrue(gbn.isCompleted());
        assertTrue(gbn.isFileCorrect(new byte[0]));
        assertEquals(0, s.framesSent);
        assertEquals(0, s.elapsedTime);
    }

    @Test
    void shouldTakeExactlyAsLongAsStopAndWaitWithWindowOne() {
        // Okno 1 = nadawca czeka na ACK każdej ramki, czyli dokładnie Stop-and-Wait
        byte[] data = file(53 * 20);
        GoBackN gbn = new GoBackN(new ScriptedChannel(), new ScriptedChannel(), CRC8, 1);
        StopAndWait saw = new StopAndWait(new ScriptedChannel(), new ScriptedChannel(), CRC8);

        long gbnTime = gbn.transmit(data).elapsedTime;
        long sawTime = saw.transmit(data).elapsedTime;

        assertEquals(sawTime, gbnTime);
        assertEquals(20L * (DATA_BITS + REPLY_DELAY), gbnTime);
    }

    // ---------------------------------------------------------------- błąd w ramce DATA

    @Test
    void shouldGoBackAndResendWholeWindowAfterCorruptedFrame() {
        // 12 ramek, psujemy 4. przesłanie = ramka #3.
        // Odbiorca wyrzuca #4..#8 (poza kolejnością), po timeoucie #3 nadawca
        // wysyła #3..#8 jeszcze raz: 12 + 6 = 18 wysłań, 6 retransmisji.
        byte[] data = file(53 * 12);
        ScriptedChannel forward = new ScriptedChannel().psuj(4, 100);
        ScriptedChannel backward = new ScriptedChannel();
        GoBackN gbn = new GoBackN(forward, backward, CRC8);

        SimulationStats s = gbn.transmit(data);

        assertTrue(gbn.isFileCorrect(data));
        assertEquals(18, s.framesSent);
        assertEquals(6, s.retransmissions);
        assertEquals(1, s.detectedErrors);
        assertEquals(0, s.undetectedErrors);
        // Każde wysłanie DATA idzie przez kanał w przód i dostaje jedną odpowiedź
        assertEquals(18, forward.getTransmissionCount());
        assertEquals(18, backward.getTransmissionCount());
        // Timeout #3: koniec jej wysyłania (4 * 464) + 2040 = 3896; potem nadawca kończy
        // bieżącą ramkę #8 (do 4176), wysyła #3..#8, #9..#11 i czeka na ostatni ACK
        assertEquals(4176 + 9L * DATA_BITS + REPLY_DELAY, s.elapsedTime);
    }

    @Test
    void shouldRetransmitAgainWhenRetransmissionIsAlsoCorrupted() {
        // 3 ramki: psujemy #0 (przesłanie 1) i jej powtórkę (przesłanie 4)
        byte[] data = file(53 * 3);
        GoBackN gbn = new GoBackN(new ScriptedChannel().psuj(1, 50).psuj(4, 50), new ScriptedChannel(), CRC8);

        SimulationStats s = gbn.transmit(data);

        assertTrue(gbn.isFileCorrect(data));
        assertEquals(2, s.detectedErrors);
        assertEquals(9, s.framesSent);                 // 3 ramki wysłane 3 razy
        assertEquals(6, s.retransmissions);
    }

    @Test
    void shouldRejectFrameWithCorruptedHeaderAndStillRecover() {
        // Bit 9 = numer sekwencyjny w nagłówku; CRC-8 to wykryje, ramka zostanie odrzucona
        byte[] data = file(53 * 4);
        GoBackN gbn = new GoBackN(new ScriptedChannel().psuj(2, 9), new ScriptedChannel(), CRC8);

        SimulationStats s = gbn.transmit(data);

        assertTrue(gbn.isFileCorrect(data));
        assertEquals(1, s.detectedErrors);
        assertEquals(3, s.retransmissions);            // #1..#3 jeszcze raz
    }

    // ---------------------------------------------------------------- błąd w potwierdzeniu

    @Test
    void shouldRecoverFromLostAckThanksToCumulativeAck() {
        // 4 ramki, psujemy 3. odpowiedź (ACK ramki #2). ACK ramki #3 doszedłby dopiero po timeoucie #2,
        // więc nadawca powtarza #2 - ale zaraz potem ACK 4 potwierdza naraz #2 i #3.
        // Bez potwierdzenia skumulowanego trzeba by powtórzyć też #3.
        byte[] data = file(53 * 4);
        GoBackN gbn = new GoBackN(new ScriptedChannel(), new ScriptedChannel().psuj(3, 10), CRC8);

        SimulationStats s = gbn.transmit(data);

        assertTrue(gbn.isFileCorrect(data));
        assertEquals(1, s.corruptedAcks);
        assertEquals(5, s.framesSent);
        assertEquals(1, s.retransmissions);
        assertEquals(0, s.detectedErrors);
        assertEquals(4L * DATA_BITS + REPLY_DELAY, s.elapsedTime);   // jak bez błędu
    }

    @Test
    void shouldNotStoreDuplicateWhenFrameIsResentAfterLostAck() {
        // 1 ramka, psujemy jej ACK: nadawca wysyła ją drugi raz, odbiorca ma ją już
        // i NIE może dopisać jej danych drugi raz do pliku
        byte[] data = file(30);
        GoBackN gbn = new GoBackN(new ScriptedChannel(), new ScriptedChannel().psuj(1, 10), CRC8);

        SimulationStats s = gbn.transmit(data);

        assertTrue(gbn.isFileCorrect(data));
        assertEquals(30, gbn.getReceivedData().length);
        assertEquals(2, s.framesSent);
        assertEquals(30 * 8L, s.usefulBits);           // dane policzone raz
    }

    @Test
    void shouldTimeoutWhenLastAckIsLost() {
        // 60 B = ramki 464 i (4 + 7 + 1) * 8 = 96 bitów; psujemy ACK ostatniej ramki.
        // Timeout #1 = 464 + 96 + 2040 = 2600, powtórka #1 do 2696, jej ACK po 2040 -> 4736
        byte[] data = file(60);
        GoBackN gbn = new GoBackN(new ScriptedChannel(), new ScriptedChannel().psuj(2, 10), CRC8);

        SimulationStats s = gbn.transmit(data);

        assertTrue(gbn.isFileCorrect(data));
        assertEquals(1, s.retransmissions);
        assertEquals(1, s.corruptedAcks);
        assertEquals(2600 + 96 + REPLY_DELAY, s.elapsedTime);
    }

    // ---------------------------------------------------------------- kanał losowy

    @Test
    void shouldAlwaysFinishAndExplainEveryWrongFileOnRandomChannel() {
        // BSC w obie strony. Plik może dojść zły tylko przez błąd, którego CRC-8 nie wykrył
        // (wtedy musi to być widać w licznikach) - nigdy przez błąd samego protokołu.
        byte[] data = file(53 * 50);
        for (int seed = 0; seed < 100; seed++) {
            GoBackN gbn = new GoBackN(new BscChannel(0.001, seed), new BscChannel(0.001, seed + 1000), CRC8);

            SimulationStats s = gbn.transmit(data);

            assertTrue(gbn.isCompleted(), "ziarno " + seed);
            if (!gbn.isFileCorrect(data)) {
                assertTrue(s.undetectedErrors > 0 || s.lostFrames > 0, "ziarno " + seed);
            }
            assertEquals(s.framesSent - 50, s.retransmissions, "ziarno " + seed);
        }
    }

    @Test
    void shouldBeFasterThanStopAndWaitOnTheSameChannel() {
        byte[] data = file(53 * 100);
        double gbnSum = 0, sawSum = 0;
        for (int seed = 0; seed < 20; seed++) {
            gbnSum += new GoBackN(new BscChannel(0.0005, seed), new BscChannel(0.0005, seed + 1000), CRC8)
                    .transmit(data).throughput();
            sawSum += new StopAndWait(new BscChannel(0.0005, seed), new BscChannel(0.0005, seed + 1000), CRC8)
                    .transmit(data).throughput();
        }
        assertTrue(gbnSum > sawSum, "GBN " + gbnSum / 20 + " vs S&W " + sawSum / 20);
    }

    @Test
    void shouldStopAfterMaxAttempts() {
        // Co drugi bit przekłamany - żadna ramka nie przejdzie
        GoBackN gbn = new GoBackN(new BscChannel(0.5, 1), new BscChannel(0.5, 2), CRC8, 7, 5, 1000);

        SimulationStats s = gbn.transmit(file(53 * 3));

        assertFalse(gbn.isCompleted());
        assertFalse(gbn.isFileCorrect(file(53 * 3)));
        assertTrue(s.framesSent > 0);
    }

    // ---------------------------------------------------------------- konstrukcja

    @Test
    void shouldRejectInvalidParameters() {
        ScriptedChannel ch = new ScriptedChannel();
        assertThrows(IllegalArgumentException.class, () -> new GoBackN(null, ch, CRC8));
        assertThrows(IllegalArgumentException.class, () -> new GoBackN(ch, null, CRC8));
        assertThrows(IllegalArgumentException.class, () -> new GoBackN(ch, ch, null));
        assertThrows(IllegalArgumentException.class, () -> new GoBackN(ch, ch, CRC8, 0));
        assertThrows(IllegalArgumentException.class, () -> new GoBackN(ch, ch, CRC8, 8));   // okno > modulo - 1
        assertThrows(IllegalArgumentException.class, () -> new GoBackN(ch, ch, CRC8, 7, 0, 1000));
        assertThrows(IllegalArgumentException.class, () -> new GoBackN(ch, ch, CRC8, 7, 10, -1));
    }

    @Test
    void shouldWorkAsArqProtocolFactory() {
        ArqProtocol.Factory factory = GoBackN::new;

        ArqProtocol protocol = factory.create(new ScriptedChannel(), new ScriptedChannel(), CRC8);

        assertEquals("Go-Back-N", protocol.getName());
        assertEquals("Go-Back-N", protocol.transmit(file(10)).protocol);
        assertEquals(GoBackN.DEFAULT_WINDOW_SIZE, ((GoBackN) protocol).getWindowSize());
    }
}
