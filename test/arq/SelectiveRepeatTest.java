package arq;

import Detection.Crc8Detector;
import Detection.ErrorDetector;
import channel.BscChannel;
import channel.ScriptedChannel;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/*
  Testy jednostkowe protokołu Selective Repeat.

  Błędy wstrzykujemy kanałem ScriptedChannel: psuj(n, bity) odwraca podane bity
  w n-tym przesłaniu (liczonym od 1).

  Wartości oczekiwane wynikają z modelu czasu (CRC-8, D = 1000):
    pełna ramka DATA = 464 bity, ACK/NACK = 40 bitów,
    odpowiedź na ramkę dochodzi 1000 + 40 + 1000 = 2040 po końcu jej wysyłania
    (i dokładnie wtedy mija timeout tej ramki),
    okno 4: 4 ramki trwają 1856 < 464 + 2040 = 2504, więc nadawca wysyła 4 ramki
    i czeka na pierwszy ACK - kolejne "paczki" po 4 ramki zaczynają się co 2504.
*/
public class SelectiveRepeatTest {

    private static final int DATA_BITS = 464;
    private static final int REPLY_DELAY = 2040;      // D + ACK + D
    private static final int ROUND_TRIP = DATA_BITS + REPLY_DELAY;   // 2504
    private static final ErrorDetector CRC8 = new Crc8Detector();

    private static byte[] file(int length) {
        byte[] data = new byte[length];
        new Random(1).nextBytes(data);
        return data;
    }

    private static SelectiveRepeat clean() {
        return new SelectiveRepeat(new ScriptedChannel(), new ScriptedChannel(), CRC8);
    }

    // ---------------------------------------------------------------- bez błędów

    @Test
    void shouldDeliverFileWithoutRetransmissionsWhenChannelIsClean() {
        byte[] data = file(53 * 100);                  // numery 0..7 zawijają się 12 razy
        SelectiveRepeat sr = clean();

        SimulationStats s = sr.transmit(data);

        assertTrue(sr.isCompleted());
        assertTrue(sr.isFileCorrect(data));
        assertEquals(100, s.framesSent);
        assertEquals(0, s.retransmissions);
        assertEquals(0, s.detectedErrors);
        assertEquals(0, s.undetectedErrors);
        assertEquals(0, s.lostFrames);
        assertEquals(100 * 53 * 8L, s.usefulBits);
        assertEquals(100 * 40L, s.ackBits);
    }

    @Test
    void shouldWaitForAckAfterEveryFourFramesBecauseWindowIsTooSmallForRoundTrip() {
        // Ramka #i startuje w (i / 4) * 2504 + (i % 4) * 464.
        // Ostatnia #99: 24 * 2504 + 3 * 464, kończy się 464 później, ACK po kolejnych 2040.
        SimulationStats s = clean().transmit(file(53 * 100));

        assertEquals(24L * ROUND_TRIP + 4 * DATA_BITS + REPLY_DELAY, s.elapsedTime);   // 63992
    }

    @Test
    void shouldBeSlowerThanGoBackNOnCleanChannel() {
        // Koszt okna 4 (zamiast 7): bez błędów GBN wypełnia łącze, SR nie
        byte[] data = file(53 * 100);
        long srTime = clean().transmit(data).elapsedTime;
        long gbnTime = new GoBackN(new ScriptedChannel(), new ScriptedChannel(), CRC8).transmit(data).elapsedTime;

        assertTrue(srTime > gbnTime, "SR " + srTime + " vs GBN " + gbnTime);
    }

    @Test
    void shouldHandleShortLastFrameAndFileSmallerThanWindow() {
        // 100 B = ramka 464 bity + ramka (4 + 47 + 1) * 8 = 416 bitów
        byte[] data = file(100);
        SelectiveRepeat sr = clean();

        SimulationStats s = sr.transmit(data);

        assertTrue(sr.isFileCorrect(data));
        assertEquals(2, s.framesSent);
        assertEquals(464 + 416 + REPLY_DELAY, s.elapsedTime);
    }

    @Test
    void shouldHandleEmptyFile() {
        SelectiveRepeat sr = clean();

        SimulationStats s = sr.transmit(new byte[0]);

        assertTrue(sr.isCompleted());
        assertTrue(sr.isFileCorrect(new byte[0]));
        assertEquals(0, s.framesSent);
        assertEquals(0, s.elapsedTime);
    }

    @Test
    void shouldTakeExactlyAsLongAsStopAndWaitWithWindowOne() {
        byte[] data = file(53 * 20);
        SelectiveRepeat sr = new SelectiveRepeat(new ScriptedChannel(), new ScriptedChannel(), CRC8, 1);
        StopAndWait saw = new StopAndWait(new ScriptedChannel(), new ScriptedChannel(), CRC8);

        long srTime = sr.transmit(data).elapsedTime;

        assertEquals(saw.transmit(data).elapsedTime, srTime);
        assertEquals(20L * ROUND_TRIP, srTime);
    }

    // ---------------------------------------------------------------- błąd w ramce DATA

    @Test
    void shouldResendOnlyTheCorruptedFrameAndBufferTheFollowingOnes() {
        // 12 ramek, psujemy 4. przesłanie = ramka #3. Odbiorca przyjmuje #4..#6 do bufora,
        // po timeoucie nadawca powtarza TYLKO #3, a odbiorca oddaje do pliku #3..#6 naraz.
        byte[] data = file(53 * 12);
        ScriptedChannel forward = new ScriptedChannel().psuj(4, 100);
        ScriptedChannel backward = new ScriptedChannel();
        SelectiveRepeat sr = new SelectiveRepeat(forward, backward, CRC8);

        SimulationStats s = sr.transmit(data);

        assertTrue(sr.isFileCorrect(data));
        assertEquals(13, s.framesSent);                // 12 + 1 powtórka
        assertEquals(1, s.retransmissions);
        assertEquals(1, s.detectedErrors);
        assertEquals(12 * 53 * 8L, s.usefulBits);      // każda ramka policzona raz
        assertEquals(13, forward.getTransmissionCount());
        assertEquals(13, backward.getTransmissionCount());
    }

    @Test
    void shouldRetransmitLessThanGoBackNAfterTheSameError() {
        // Ten sam błąd (ramka #3 z 12): GBN powtarza #3..#8 (6 ramek), SR tylko #3
        byte[] data = file(53 * 12);
        SimulationStats sr = new SelectiveRepeat(new ScriptedChannel().psuj(4, 100), new ScriptedChannel(), CRC8)
                .transmit(data);
        SimulationStats gbn = new GoBackN(new ScriptedChannel().psuj(4, 100), new ScriptedChannel(), CRC8)
                .transmit(data);

        assertEquals(1, sr.retransmissions);
        assertEquals(6, gbn.retransmissions);
    }

    @Test
    void shouldRetransmitAgainWhenRetransmissionIsAlsoCorrupted() {
        // 3 ramki: psujemy #0 (przesłanie 1) i jej powtórkę (przesłanie 4).
        // #1 i #2 czekają w buforze, powtarzana jest tylko #0 - dwa razy.
        byte[] data = file(53 * 3);
        SelectiveRepeat sr = new SelectiveRepeat(new ScriptedChannel().psuj(1, 50).psuj(4, 50), new ScriptedChannel(), CRC8);

        SimulationStats s = sr.transmit(data);

        assertTrue(sr.isFileCorrect(data));
        assertEquals(2, s.detectedErrors);
        assertEquals(5, s.framesSent);
        assertEquals(2, s.retransmissions);
    }

    @Test
    void shouldRejectFrameWithCorruptedHeaderAndResendOnlyIt() {
        // Bit 9 = numer sekwencyjny ramki #1; CRC-8 to wykryje
        byte[] data = file(53 * 4);
        SelectiveRepeat sr = new SelectiveRepeat(new ScriptedChannel().psuj(2, 9), new ScriptedChannel(), CRC8);

        SimulationStats s = sr.transmit(data);

        assertTrue(sr.isFileCorrect(data));
        assertEquals(1, s.detectedErrors);
        assertEquals(1, s.retransmissions);
    }

    // ---------------------------------------------------------------- błąd w potwierdzeniu

    @Test
    void shouldResendFrameWhoseAckWasLostEvenIfLaterAckArrived() {
        // 4 ramki, psujemy ACK ramki #2. ACK ramki #3 NIE potwierdza #2 (nie jest skumulowany),
        // więc #2 musi przejść timeout i powtórkę:
        // timeout #2 = 3 * 464 + 2040 = 3432, powtórka do 3896, jej ACK po 2040 -> 5936
        byte[] data = file(53 * 4);
        SelectiveRepeat sr = new SelectiveRepeat(new ScriptedChannel(), new ScriptedChannel().psuj(3, 10), CRC8);

        SimulationStats s = sr.transmit(data);

        assertTrue(sr.isFileCorrect(data));
        assertEquals(1, s.corruptedAcks);
        assertEquals(5, s.framesSent);
        assertEquals(1, s.retransmissions);
        assertEquals(3 * DATA_BITS + REPLY_DELAY + DATA_BITS + REPLY_DELAY, s.elapsedTime);
    }

    @Test
    void shouldTimeoutWhenLastAckIsLost() {
        // 60 B = ramki 464 i 96 bitów; timeout #1 = 464 + 96 + 2040 = 2600, powtórka do 2696, ACK -> 4736
        byte[] data = file(60);
        SelectiveRepeat sr = new SelectiveRepeat(new ScriptedChannel(), new ScriptedChannel().psuj(2, 10), CRC8);

        SimulationStats s = sr.transmit(data);

        assertTrue(sr.isFileCorrect(data));
        assertEquals(1, s.retransmissions);
        assertEquals(2600 + 96 + REPLY_DELAY, s.elapsedTime);
    }

    @Test
    void shouldRecognizeDuplicatesWhenWholeWindowOfAcksIsLost() {
        // Najgorszy przypadek dla rozmiaru okna: odbiorca przyjął #0..#3 i czeka na numery 4..7,
        // a wszystkie 4 ACK-i giną - nadawca powtarza stare 0, 1, 2, 3.
        // Przy oknie 4 (= 8 / 2) odbiorca rozpoznaje je jako duplikaty i NIE zapisuje drugi raz.
        byte[] data = file(53 * 10);
        ScriptedChannel backward = new ScriptedChannel().psuj(1, 10).psuj(2, 10).psuj(3, 10).psuj(4, 10);
        SelectiveRepeat sr = new SelectiveRepeat(new ScriptedChannel(), backward, CRC8);

        SimulationStats s = sr.transmit(data);

        assertTrue(sr.isFileCorrect(data));
        assertEquals(data.length, sr.getReceivedData().length);
        assertEquals(4, s.corruptedAcks);
        assertEquals(4, s.retransmissions);
        assertEquals(10 * 53 * 8L, s.usefulBits);       // duplikaty nie liczą się jako dane
        assertEquals(0, s.undetectedErrors);
    }

    // ---------------------------------------------------------------- kanał losowy

    @Test
    void shouldAlwaysFinishAndExplainEveryWrongFileOnRandomChannel() {
        byte[] data = file(53 * 50);
        for (int seed = 0; seed < 100; seed++) {
            SelectiveRepeat sr = new SelectiveRepeat(new BscChannel(0.001, seed), new BscChannel(0.001, seed + 1000), CRC8);

            SimulationStats s = sr.transmit(data);

            assertTrue(sr.isCompleted(), "ziarno " + seed);
            if (!sr.isFileCorrect(data)) {
                assertTrue(s.undetectedErrors > 0 || s.lostFrames > 0, "ziarno " + seed);
            }
            assertEquals(s.framesSent - 50, s.retransmissions, "ziarno " + seed);
        }
    }

    @Test
    void shouldBeFasterThanGoBackNWhenChannelHasErrors() {
        // p = 0.001: co trzecia ramka uszkodzona - GBN traci całe okno, SR jedną ramkę
        byte[] data = file(53 * 100);
        double srSum = 0, gbnSum = 0;
        for (int seed = 0; seed < 20; seed++) {
            srSum += new SelectiveRepeat(new BscChannel(0.001, seed), new BscChannel(0.001, seed + 1000), CRC8)
                    .transmit(data).throughput();
            gbnSum += new GoBackN(new BscChannel(0.001, seed), new BscChannel(0.001, seed + 1000), CRC8)
                    .transmit(data).throughput();
        }
        assertTrue(srSum > gbnSum, "SR " + srSum / 20 + " vs GBN " + gbnSum / 20);
    }

    @Test
    void shouldStopAfterMaxAttempts() {
        SelectiveRepeat sr = new SelectiveRepeat(new BscChannel(0.5, 1), new BscChannel(0.5, 2), CRC8, 4, 5, 1000);

        SimulationStats s = sr.transmit(file(53 * 3));

        assertFalse(sr.isCompleted());
        assertFalse(sr.isFileCorrect(file(53 * 3)));
        assertTrue(s.framesSent > 0);
    }

    // ---------------------------------------------------------------- konstrukcja

    @Test
    void shouldRejectInvalidParameters() {
        ScriptedChannel ch = new ScriptedChannel();
        assertThrows(IllegalArgumentException.class, () -> new SelectiveRepeat(null, ch, CRC8));
        assertThrows(IllegalArgumentException.class, () -> new SelectiveRepeat(ch, null, CRC8));
        assertThrows(IllegalArgumentException.class, () -> new SelectiveRepeat(ch, ch, null));
        assertThrows(IllegalArgumentException.class, () -> new SelectiveRepeat(ch, ch, CRC8, 0));
        assertThrows(IllegalArgumentException.class, () -> new SelectiveRepeat(ch, ch, CRC8, 5));   // okno > modulo / 2
        assertThrows(IllegalArgumentException.class, () -> new SelectiveRepeat(ch, ch, CRC8, 4, 0, 1000));
        assertThrows(IllegalArgumentException.class, () -> new SelectiveRepeat(ch, ch, CRC8, 4, 10, -1));
    }

    @Test
    void shouldWorkAsArqProtocolFactory() {
        ArqProtocol.Factory factory = SelectiveRepeat::new;

        ArqProtocol protocol = factory.create(new ScriptedChannel(), new ScriptedChannel(), CRC8);

        assertEquals("Selective Repeat", protocol.getName());
        assertEquals("Selective Repeat", protocol.transmit(file(10)).protocol);
        assertEquals(SelectiveRepeat.DEFAULT_WINDOW_SIZE, ((SelectiveRepeat) protocol).getWindowSize());
    }
}
