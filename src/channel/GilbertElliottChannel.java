package channel;

import java.util.Random;

/**
 * Kanał Gilberta-Elliotta (model Markowa z dwoma stanami: DOBRY i ZŁY).
 * Służy do symulacji błędów grupowych (seryjnych) występujących w rzeczywistych łączach,
 * w przeciwieństwie do bezpamięciowego kanału BSC.
 */
public class GilbertElliottChannel implements Channel {
    private final double pGood;
    private final double pBad;
    private final double pGoodToBad;
    private final double pBadToGood;
    private final Random random;
    private boolean bad;

    /**
     * Tworzy kanał Gilberta-Elliotta z ustalonym ziarnem generatora (powtarzalne wyniki).
     *
     * @param pGood      prawdopodobieństwo przekłamania bitu w stanie dobrym [0, 1]
     * @param pBad       prawdopodobieństwo przekłamania bitu w stanie złym [0, 1]
     * @param pGoodToBad prawdopodobieństwo przejścia ze stanu dobrego do złego po bicie [0, 1]
     * @param pBadToGood prawdopodobieństwo przejścia ze stanu złego do dobrego po bicie [0, 1]
     * @param seed       ziarno generatora liczb pseudolosowych
     */
    public GilbertElliottChannel(double pGood, double pBad,
                                 double pGoodToBad, double pBadToGood, long seed) {
        walidujParametry(pGood, pBad, pGoodToBad, pBadToGood);
        this.pGood = pGood;
        this.pBad = pBad;
        this.pGoodToBad = pGoodToBad;
        this.pBadToGood = pBadToGood;
        this.random = new Random(seed);

        // Stan początkowy z rozkładu stacjonarnego (kanał od razu "rozgrzany")
        double piZ = pGoodToBad / (pGoodToBad + pBadToGood);
        this.bad = random.nextDouble() < piZ;
    }

    /**
     * Tworzy kanał Gilberta-Elliotta z losowym ziarnem generatora.
     */
    public GilbertElliottChannel(double pGood, double pBad,
                                 double pGoodToBad, double pBadToGood) {
        this(pGood, pBad, pGoodToBad, pBadToGood, new Random().nextLong());
    }

    private static void walidujParametry(double pGood, double pBad,
                                         double pGoodToBad, double pBadToGood) {
        if (!czyPoprawnePrawdopodobienstwo(pGood)
                || !czyPoprawnePrawdopodobienstwo(pBad)
                || !czyPoprawnePrawdopodobienstwo(pGoodToBad)
                || !czyPoprawnePrawdopodobienstwo(pBadToGood)) {
            throw new IllegalArgumentException(
                    "Wszystkie prawdopodobieństwa muszą należeć do przedziału [0, 1].");
        }
        if (pGoodToBad + pBadToGood == 0.0) {
            throw new IllegalArgumentException(
                    "Suma pGoodToBad + pBadToGood nie może wynosić 0 (stan kanału nigdy by się nie zmienił).");
        }
    }

    private static boolean czyPoprawnePrawdopodobienstwo(double p) {
        return !Double.isNaN(p) && p >= 0.0 && p <= 1.0;
    }

    /**
     * Tworzy kanał o zadanym średnim BER przy pGood = 0 oraz zadanej średniej długości pobytu w stanie złym.
     *
     * @param averageBer    docelowa średnia stopa błędów z przedziału (0, pBad)
     * @param pBad          prawdopodobieństwo błędu w stanie złym z przedziału (0, 1]
     * @param meanBadLength średnia długość pobytu w stanie złym (>= 1)
     * @param seed          ziarno generatora liczb pseudolosowych
     */
    public static GilbertElliottChannel forAverageBer(double averageBer, double pBad,
                                                      double meanBadLength, long seed) {
        if (Double.isNaN(averageBer) || Double.isNaN(pBad) || Double.isNaN(meanBadLength)) {
            throw new IllegalArgumentException("Parametry nie mogą być NaN.");
        }
        if (pBad <= 0.0 || pBad > 1.0) {
            throw new IllegalArgumentException("Parametr pBad musi należeć do przedziału (0, 1].");
        }
        if (averageBer <= 0.0 || averageBer >= pBad) {
            throw new IllegalArgumentException(
                    "Parametr averageBer musi należeć do przedziału otwartego (0, pBad).");
        }
        if (meanBadLength < 1.0 || Double.isInfinite(meanBadLength)) {
            throw new IllegalArgumentException("Parametr meanBadLength musi być skończony i >= 1.");
        }

        double piZ = averageBer / pBad;
        double pBadToGood = 1.0 / meanBadLength;
        double pGoodToBad = (piZ * pBadToGood) / (1.0 - piZ);

        return new GilbertElliottChannel(0.0, pBad, pGoodToBad, pBadToGood, seed);
    }

    @Override
    public byte[] transmit(byte[] data) {
        if (data == null) {
            throw new IllegalArgumentException("Przesyłana tablica bajtów nie może być null.");
        }

        byte[] kopia = data.clone();
        int nBitow = kopia.length * 8;

        for (int i = 0; i < nBitow; i++) {
            double p = bad ? pBad : pGood;
            if (random.nextDouble() < p) {
                Channel.flipBit(kopia, i);
            }

            // Zmiana stanu następuje PO przetworzeniu bitu
            if (bad) {
                if (random.nextDouble() < pBadToGood) {
                    bad = false;
                }
            } else {
                if (random.nextDouble() < pGoodToBad) {
                    bad = true;
                }
            }
        }

        return kopia;
    }

    /**
     * Teoretyczna średnia stopa błędów (BER) wynikająca z rozkładu stacjonarnego.
     */
    public double averageBer() {
        double piZ = pGoodToBad / (pGoodToBad + pBadToGood);
        return (1.0 - piZ) * pGood + piZ * pBad;
    }

    /**
     * Teoretyczna średnia długość pobytu w stanie złym (w bitach).
     */
    public double meanBadLength() {
        return 1.0 / pBadToGood;
    }

    /**
     * Zwraca aktualny stan kanału (true = stan ZŁY, false = stan DOBRY).
     */
    public boolean isBad() {
        return bad;
    }

    public double getPGood() {
        return pGood;
    }

    public double getPBad() {
        return pBad;
    }

    public double getPGoodToBad() {
        return pGoodToBad;
    }

    public double getPBadToGood() {
        return pBadToGood;
    }

    @Override
    public String toString() {
        return "GE(pG=" + pGood + ", pB=" + pBad
                + ", G->Z=" + pGoodToBad + ", Z->G=" + pBadToGood + ")";
    }
}