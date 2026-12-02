package channel;

import java.util.Random;

/**
 * Binarny kanał symetryczny (BSC - Binary Symmetric Channel).
 * Każdy bit ramki jest niezależnie odwracany z prawdopodobieństwem p.
 */
public class BscChannel implements Channel {
    private final double p;
    private final Random random;

    /**
     * Tworzy kanał BSC z ustalonym ziarnem generatora (powtarzalne wyniki).
     *
     * @param p    prawdopodobieństwo przekłamania pojedynczego bitu, z zakresu [0, 1]
     * @param seed ziarno generatora liczb pseudolosowych
     */
    public BscChannel(double p, long seed) {
        if (Double.isNaN(p) || p < 0.0 || p > 1.0) {
            throw new IllegalArgumentException(
                    "Prawdopodobieństwo błędu p musi należeć do przedziału [0, 1], podano: " + p);
        }
        this.p = p;
        this.random = new Random(seed);
    }

    /**
     * Tworzy kanał BSC z losowym ziarnem generatora.
     *
     * @param p prawdopodobieństwo przekłamania pojedynczego bitu, z zakresu [0, 1]
     */
    public BscChannel(double p) {
        if (Double.isNaN(p) || p < 0.0 || p > 1.0) {
            throw new IllegalArgumentException(
                    "Prawdopodobieństwo błędu p musi należeć do przedziału [0, 1], podano: " + p);
        }
        this.p = p;
        this.random = new Random();
    }

    @Override
    public byte[] transmit(byte[] data) {
        if (data == null) {
            throw new IllegalArgumentException("Przesyłana tablica bajtów nie może być null.");
        }

        // Pracujemy na kopii, aby nie modyfikować oryginalnej ramki nadawcy
        byte[] corrupted = data.clone();
        int totalBits = corrupted.length * 8;

        for (int i = 0; i < totalBits; i++) {
            if (random.nextDouble() < p) {
                Channel.flipBit(corrupted, i);
            }
        }

        return corrupted;
    }

    public double getP() {
        return p;
    }

    @Override
    public String toString() {
        return "BSC(p=" + p + ")";
    }
}