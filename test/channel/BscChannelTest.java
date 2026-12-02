package channel;

import org.junit.jupiter.api.Test;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Testy jednostkowe poprawności działania kanału BscChannel (zadanie B2.1).
 */
public class BscChannelTest {

    @Test
    void shouldNotFlipAnyBitWhenPIsZero() {
        BscChannel channel = new BscChannel(0.0, 12345L);
        byte[] input = {0x00, 0x55, (byte) 0xAA, (byte) 0xFF, 0x12};

        byte[] output = channel.transmit(input);

        assertArrayEquals(input, output);
        assertEquals(0, Channel.countDifferingBits(input, output));
    }

    @Test
    void shouldFlipEveryBitWhenPIsOne() {
        BscChannel channel = new BscChannel(1.0, 12345L);
        byte[] input = {0x00, 0x55, (byte) 0xAA, (byte) 0xFF, 0x12};
        int totalBits = input.length * 8;

        byte[] output = channel.transmit(input);

        assertEquals(totalBits, Channel.countDifferingBits(input, output));
    }

    @Test
    void shouldNotModifyOriginalArray() {
        BscChannel channel = new BscChannel(0.5, 42L);
        byte[] original = {10, 20, 30, 40, 50, 60};
        byte[] backup = original.clone();

        channel.transmit(original);

        assertArrayEquals(backup, original);
    }

    @Test
    void shouldProduceIdenticalResultsForSameSeed() {
        BscChannel channel1 = new BscChannel(0.15, 98765L);
        BscChannel channel2 = new BscChannel(0.15, 98765L);
        byte[] frame = new byte[58];

        for (int i = 0; i < 10; i++) {
            assertArrayEquals(channel1.transmit(frame), channel2.transmit(frame));
        }
    }

    @Test
    void shouldProduceDifferentPatternsAcrossConsecutiveTransmissions() {
        // Weryfikacja pułapki z sekcji 4.3 (Random nie może być tworzony w transmit)
        BscChannel channel = new BscChannel(0.5, 123L);
        byte[] frame = new byte[64];

        byte[] first = channel.transmit(frame);
        boolean foundDifferent = false;

        for (int i = 0; i < 10; i++) {
            byte[] next = channel.transmit(frame);
            if (!Arrays.equals(first, next)) {
                foundDifferent = true;
                break;
            }
        }

        assertTrue(foundDifferent, "Kolejne wywołania transmit() powinny generować różne wzory błędów.");
    }

    @Test
    void shouldMatchExpectedAverageBitErrors() {
        double p = 0.05;
        int trials = 10_000;
        int frameBytes = 58;
        int nBits = frameBytes * 8;

        BscChannel channel = new BscChannel(p, 2026L);
        byte[] frame = new byte[frameBytes];

        long totalFlipped = 0;
        for (int t = 0; t < trials; t++) {
            byte[] received = channel.transmit(frame);
            totalFlipped += Channel.countDifferingBits(frame, received);
        }

        double measuredAvg = (double) totalFlipped / trials;
        double expectedAvg = nBits * p; // 464 * 0.05 = 23.2

        // Tolerancja 2% względem wartości teoretycznej
        assertEquals(expectedAvg, measuredAvg, expectedAvg * 0.02);
    }

    @Test
    void shouldValidateConstructorAndTransmitArguments() {
        assertThrows(IllegalArgumentException.class, () -> new BscChannel(-0.1));
        assertThrows(IllegalArgumentException.class, () -> new BscChannel(1.5));
        assertThrows(IllegalArgumentException.class, () -> new BscChannel(-0.01, 1L));
        assertThrows(IllegalArgumentException.class, () -> new BscChannel(1.01, 1L));
        assertThrows(IllegalArgumentException.class, () -> new BscChannel(Double.NaN));

        BscChannel validChannel = new BscChannel(0.01);
        assertThrows(IllegalArgumentException.class, () -> validChannel.transmit(null));
    }

    @Test
    void shouldWorkForArbitraryFrameLengths() {
        BscChannel channel = new BscChannel(0.1, 777L);

        byte[] shortAckFrame = new byte[5];   // np. ramka ACK (40 bitów)
        byte[] shortDataFrame = new byte[16]; // np. ramka DATA po zmianie osoby A (128 bitów)

        assertEquals(5, channel.transmit(shortAckFrame).length);
        assertEquals(16, channel.transmit(shortDataFrame).length);
    }
}