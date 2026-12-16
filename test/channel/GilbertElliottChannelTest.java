package channel;

import org.junit.jupiter.api.Test;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Testy jednostkowe kanału Gilberta-Elliotta (zadanie B2).
 * Weryfikują przypadki brzegowe, przechodzenie stanu między ramkami,
 * zgodność z teorią łańcucha Markowa oraz walidację parametrów.
 */
public class GilbertElliottChannelTest {

    @Test
    void shouldNotFlipAnyBitWhenBothProbabilitiesAreZero() {
        GilbertElliottChannel channel = new GilbertElliottChannel(0.0, 0.0, 0.01, 0.1, 12345L);
        byte[] input = {0x00, 0x55, (byte) 0xAA, (byte) 0xFF, 0x12};

        byte[] output = channel.transmit(input);

        assertArrayEquals(input, output);
        assertEquals(0, Channel.countDifferingBits(input, output));
    }

    @Test
    void shouldFlipEveryBitWhenBothProbabilitiesAreOne() {
        GilbertElliottChannel channel = new GilbertElliottChannel(1.0, 1.0, 0.01, 0.1, 12345L);
        byte[] input = {0x00, 0x55, (byte) 0xAA, (byte) 0xFF, 0x12};

        byte[] output = channel.transmit(input);

        assertEquals(input.length * 8, Channel.countDifferingBits(input, output));
    }

    @Test
    void shouldBehaveLikeBscWhenPGoodEqualsPBad() {
        double p = 0.01;
        int trials = 10_000;
        int frameBytes = 58;
        int nBits = frameBytes * 8;

        GilbertElliottChannel channel = new GilbertElliottChannel(p, p, 0.01, 0.1, 2026L);
        byte[] frame = new byte[frameBytes];

        long totalFlipped = 0;
        for (int t = 0; t < trials; t++) {
            byte[] received = channel.transmit(frame);
            totalFlipped += Channel.countDifferingBits(frame, received);
        }

        double measuredAvg = (double) totalFlipped / trials;
        double expectedAvg = nBits * p;

        assertEquals(expectedAvg, measuredAvg, expectedAvg * 0.02);
    }

    @Test
    void shouldMatchTheoreticalAverageBerInLongRun() {
        // Przykład 1 z sekcji 6: pG = 0, pB = 0.5, G->Z = 0.001, Z->G = 0.1
        GilbertElliottChannel channel = new GilbertElliottChannel(0.0, 0.5, 0.001, 0.1, 42L);
        assertEquals(0.0049505, channel.averageBer(), 1e-7);

        int totalBytes = 2_500_000; // 2 * 10^7 bitów
        byte[] zeros = new byte[totalBytes];
        byte[] received = channel.transmit(zeros);

        long errors = Channel.countDifferingBits(zeros, received);
        double measuredBer = (double) errors / (totalBytes * 8L);

        assertEquals(channel.averageBer(), measuredBer, channel.averageBer() * 0.05);
    }

    @Test
    void shouldProduceBurstErrorsWithHighConditionalProbability() {
        // Przykład 1: P(błąd | poprzedni bit błędny) = 0.9 * 0.5 = 0.45 >> averageBer
        GilbertElliottChannel channel = new GilbertElliottChannel(0.0, 0.5, 0.001, 0.1, 999L);
        int totalBytes = 625_000; // 5 * 10^6 bitów
        long totalBits = totalBytes * 8L;

        byte[] zeros = new byte[totalBytes];
        byte[] received = channel.transmit(zeros);

        long prevErrorCount = 0;
        long consecutiveErrorCount = 0;
        boolean prevWasError = false;

        for (long i = 0; i < totalBits; i++) {
            int byteIdx = (int) (i / 8);
            int bitOffset = 7 - (int) (i % 8);
            boolean isError = ((received[byteIdx] >> bitOffset) & 1) == 1;

            if (prevWasError) {
                prevErrorCount++;
                if (isError) {
                    consecutiveErrorCount++;
                }
            }
            prevWasError = isError;
        }

        double conditionalProb = (double) consecutiveErrorCount / prevErrorCount;
        assertEquals(0.45, conditionalProb, 0.02);
        assertTrue(conditionalProb > channel.averageBer() * 50);
    }

    @Test
    void shouldMatchTheoreticalMeanBurstLength() {
        // Przykład 2: pG = 0, pB = 1.0, G->Z = 0.01, Z->G = 0.2 -> seria = 5 bitów, BER = 0.047619
        GilbertElliottChannel channel = new GilbertElliottChannel(0.0, 1.0, 0.01, 0.2, 777L);
        assertEquals(5.0, channel.meanBadLength(), 1e-9);
        assertEquals(0.047619, channel.averageBer(), 1e-6);

        int totalBytes = 250_000; // 2 * 10^6 bitów
        long totalBits = totalBytes * 8L;
        byte[] zeros = new byte[totalBytes];
        byte[] received = channel.transmit(zeros);

        long errorBits = 0;
        long burstCount = 0;
        boolean inBurst = false;

        for (long i = 0; i < totalBits; i++) {
            int byteIdx = (int) (i / 8);
            int bitOffset = 7 - (int) (i % 8);
            boolean isError = ((received[byteIdx] >> bitOffset) & 1) == 1;

            if (isError) {
                errorBits++;
                if (!inBurst) {
                    burstCount++;
                    inBurst = true;
                }
            } else {
                inBurst = false;
            }
        }

        double measuredBer = (double) errorBits / totalBits;
        double measuredMeanBurst = (double) errorBits / burstCount;

        assertEquals(channel.averageBer(), measuredBer, channel.averageBer() * 0.03);
        assertEquals(5.0, measuredMeanBurst, 5.0 * 0.03);
    }

    @Test
    void shouldPreserveChannelStateAcrossMultipleTransmitCalls() {
        // 1000 x transmit(1 B) musi dać identyczny ciąg błędów co 1 x transmit(1000 B)
        GilbertElliottChannel chManyCalls = new GilbertElliottChannel(0.0, 0.5, 0.01, 0.1, 12345L);
        GilbertElliottChannel chSingleCall = new GilbertElliottChannel(0.0, 0.5, 0.01, 0.1, 12345L);

        byte[] assembled = new byte[1000];
        byte[] oneByte = new byte[1];
        for (int i = 0; i < 1000; i++) {
            assembled[i] = chManyCalls.transmit(oneByte)[0];
        }

        byte[] singleResult = chSingleCall.transmit(new byte[1000]);
        assertArrayEquals(singleResult, assembled);
    }

    @Test
    void shouldProduceIdenticalResultsForSameSeed() {
        GilbertElliottChannel ch1 = new GilbertElliottChannel(0.001, 0.5, 0.01, 0.1, 54321L);
        GilbertElliottChannel ch2 = new GilbertElliottChannel(0.001, 0.5, 0.01, 0.1, 54321L);
        byte[] frame = new byte[58];

        for (int i = 0; i < 10; i++) {
            assertArrayEquals(ch1.transmit(frame), ch2.transmit(frame));
            assertEquals(ch1.isBad(), ch2.isBad());
        }
    }

    @Test
    void shouldNotModifyOriginalArray() {
        GilbertElliottChannel channel = new GilbertElliottChannel(0.1, 0.8, 0.05, 0.05, 111L);
        byte[] original = {10, 20, 30, 40, 50, 60};
        byte[] backup = original.clone();

        channel.transmit(original);

        assertArrayEquals(backup, original);
    }

    @Test
    void shouldCreateChannelFromAverageBer() {
        // Przykład 3: forAverageBer(0.001, 0.5, 10, seed)
        GilbertElliottChannel channel = GilbertElliottChannel.forAverageBer(0.001, 0.5, 10.0, 12345L);

        assertEquals(0.001, channel.averageBer(), 1e-12);
        assertEquals(10.0, channel.meanBadLength(), 1e-12);
        assertEquals(0.00020040, channel.getPGoodToBad(), 1e-8);
        assertEquals(0.1, channel.getPBadToGood(), 1e-12);

        int totalBytes = 625_000; // 5 * 10^6 bitów
        byte[] zeros = new byte[totalBytes];
        byte[] received = channel.transmit(zeros);

        double measuredBer = (double) Channel.countDifferingBits(zeros, received) / (totalBytes * 8L);
        assertEquals(0.001, measuredBer, 0.001 * 0.05);
    }

    @Test
    void shouldValidateArguments() {
        assertThrows(IllegalArgumentException.class, () -> new GilbertElliottChannel(-0.1, 0.5, 0.01, 0.1, 1L));
        assertThrows(IllegalArgumentException.class, () -> new GilbertElliottChannel(0.0, 1.5, 0.01, 0.1, 1L));
        assertThrows(IllegalArgumentException.class, () -> new GilbertElliottChannel(0.0, 0.5, -0.01, 0.1, 1L));
        assertThrows(IllegalArgumentException.class, () -> new GilbertElliottChannel(0.0, 0.5, 0.01, 1.1, 1L));
        assertThrows(IllegalArgumentException.class, () -> new GilbertElliottChannel(Double.NaN, 0.5, 0.01, 0.1, 1L));
        assertThrows(IllegalArgumentException.class, () -> new GilbertElliottChannel(0.0, 0.5, 0.0, 0.0, 1L));

        assertThrows(IllegalArgumentException.class, () -> GilbertElliottChannel.forAverageBer(0.0, 0.5, 10.0, 1L));
        assertThrows(IllegalArgumentException.class, () -> GilbertElliottChannel.forAverageBer(0.5, 0.5, 10.0, 1L));
        assertThrows(IllegalArgumentException.class, () -> GilbertElliottChannel.forAverageBer(0.6, 0.5, 10.0, 1L));
        assertThrows(IllegalArgumentException.class, () -> GilbertElliottChannel.forAverageBer(0.001, 0.5, 0.5, 1L));

        GilbertElliottChannel valid = new GilbertElliottChannel(0.0, 0.5, 0.01, 0.1, 1L);
        assertThrows(IllegalArgumentException.class, () -> valid.transmit(null));
    }

    @Test
    void shouldWorkForArbitraryFrameLengths() {
        GilbertElliottChannel channel = new GilbertElliottChannel(0.0, 0.5, 0.01, 0.1, 333L);

        assertEquals(5, channel.transmit(new byte[5]).length);
        assertEquals(16, channel.transmit(new byte[16]).length);
        assertEquals(58, channel.transmit(new byte[58]).length);
    }
}