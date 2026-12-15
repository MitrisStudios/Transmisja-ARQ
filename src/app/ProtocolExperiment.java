package app;

import Detection.Crc8Detector;
import Detection.ErrorDetector;
import Detection.ParityDetector;
import arq.ArqProtocol;
import arq.SimulationStats;
import arq.StopAndWait;
import channel.BscChannel;
import channel.Channel;
import channel.GilbertElliottChannel;
import frame.FileSplitter;
import frame.Frame;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Random;

/**
 * Eksperyment porównawczy protokołów ARQ, modeli kanałów oraz kodów detekcyjnych (zadanie B3).
 * Porównuje działanie protokołów (Stop-and-Wait, docelowo także Go-Back-N i Selective Repeat)
 * w kanale bezpamięciowym BSC oraz kanale z błędami grupowymi Gilberta-Elliotta
 * przy tym samym średnim BER, zapisując uśrednione wyniki w konsoli i szczegółowe dane w CSV.
 */
public class ProtocolExperiment {

    private static final int RAMEK_W_PLIKU = 100;
    private static final int ROZMIAR_PLIKU = RAMEK_W_PLIKU * Frame.PAYLOAD_SIZE; // 5300 B
    private static final int PRZEBIEGI = 20;
    private static final long SEED = 12345L;

    private static final double[] WARTOSCI_BER = {0.0001, 0.0005, 0.001, 0.002, 0.005};
    private static final double GE_P_BAD = 0.5;
    private static final double GE_MEAN_BAD_LENGTH = 10.0;

    private static final Path SCIEZKA_CSV = Path.of("wyniki", "wyniki_protokoly.csv");

    public static void main(String[] args) throws IOException {
        // Powtarzalny plik testowy: 5300 losowych bajtów (100 pełnych ramek)
        byte[] plik = new byte[ROZMIAR_PLIKU];
        new Random(SEED).nextBytes(plik);

        ArqProtocol.Factory[] protokoly = {
                StopAndWait::new,
                // GoBackN::new,         // odkomentować, gdy osoba A doda Go-Back-N
                // SelectiveRepeat::new, // odkomentować, gdy osoba A doda Selective Repeat
        };

        String[] typyKanalow = {"BSC", "GE"};
        ErrorDetector[] detektory = {new ParityDetector(), new Crc8Detector()};

        Files.createDirectories(SCIEZKA_CSV.getParent());

        System.out.println("Eksperyment porównawczy ARQ | plik: " + ROZMIAR_PLIKU + " B ("
                + RAMEK_W_PLIKU + " ramek) | przebiegi: " + PRZEBIEGI
                + " | GE(pBad=" + GE_P_BAD + ", L=" + (int) GE_MEAN_BAD_LENGTH + ")");

        String naglowek = String.format(
                "%-16s | %-5s | %-11s | %-7s | %-11s | %-11s | %-11s | %-12s | %-10s | %-8s | %-8s | %s",
                "Protokół", "Kanał", "Kod", "BER", "Próby/ramkę", "Teoria(BSC)",
                "Efektywność", "Przepustow.", "Niewykryte", "Zgubione", "Pliki OK", "Ukończone");
        System.out.println(naglowek);
        String linia = "-".repeat(naglowek.length());
        System.out.println(linia);

        try (PrintWriter csv = new PrintWriter(Files.newBufferedWriter(SCIEZKA_CSV, StandardCharsets.UTF_8))) {
            csv.println(SimulationStats.csvHeader() + ",kanal,przebieg,ukonczono,plik_poprawny");

            for (ArqProtocol.Factory fabryka : protokoly) {
                for (String typKanalu : typyKanalow) {
                    for (ErrorDetector detektor : detektory) {
                        for (double ber : WARTOSCI_BER) {
                            SimulationStats suma = new SimulationStats();
                            int plikiOk = 0;
                            int ukonczone = 0;
                            String nazwaProtokolu = "";

                            for (int przebieg = 0; przebieg < PRZEBIEGI; przebieg++) {
                                long seedPrzod = SEED + 2L * przebieg;
                                long seedTyl = SEED + 2L * przebieg + 1;

                                Channel wPrzod = utworzKanal(typKanalu, ber, seedPrzod);
                                Channel wTyl = utworzKanal(typKanalu, ber, seedTyl);

                                ArqProtocol protokol = fabryka.create(wPrzod, wTyl, detektor);
                                nazwaProtokolu = protokol.getName();

                                SimulationStats s = protokol.transmit(plik);
                                s.p = ber;
                                if ("brak".equals(s.protocol)) {
                                    s.protocol = nazwaProtokolu;
                                }
                                if ("nieznany".equals(s.detector)) {
                                    s.detector = detektor.getName();
                                }

                                boolean ok = protokol.isFileCorrect(plik);
                                boolean ukonczonoPrzebieg = protokol.isCompleted();

                                if (ok) {
                                    plikiOk++;
                                }
                                if (ukonczonoPrzebieg) {
                                    ukonczone++;
                                }
                                dodaj(suma, s);

                                csv.printf(Locale.US, "%s,%s,%d,%b,%b%n",
                                        s.toCsvRow(), typKanalu, przebieg, ukonczonoPrzebieg, ok);
                            }

                            String probyTekst = (ukonczone == PRZEBIEGI)
                                    ? String.format(Locale.US, "%.3f",
                                    (double) suma.framesSent / (RAMEK_W_PLIKU * PRZEBIEGI))
                                    : "-";

                            String teoriaTekst = "BSC".equals(typKanalu)
                                    ? String.format(Locale.US, "%.3f",
                                    probyTeoriaBsc(plik.length, detektor, ber))
                                    : "-";

                            System.out.printf(Locale.US,
                                    "%-16s | %-5s | %-11s | %-7.4f | %-11s | %-11s | %-11.4f | %-12.4f | %-10.2f | %-8.2f | %-8s | %s%n",
                                    nazwaProtokolu,
                                    typKanalu,
                                    detektor.getName(),
                                    ber,
                                    probyTekst,
                                    teoriaTekst,
                                    suma.efficiency(),
                                    suma.throughput(),
                                    (double) suma.undetectedErrors / PRZEBIEGI,
                                    (double) suma.lostFrames / PRZEBIEGI,
                                    plikiOk + "/" + PRZEBIEGI,
                                    ukonczone + "/" + PRZEBIEGI);
                        }
                        System.out.println(linia);
                    }
                }
            }
        }

        System.out.println("Zapisano szczegółowe wyniki przebiegów do pliku: " + SCIEZKA_CSV.toAbsolutePath());
    }

    private static Channel utworzKanal(String typKanalu, double ber, long seed) {
        if ("BSC".equals(typKanalu)) {
            return new BscChannel(ber, seed);
        }
        if ("GE".equals(typKanalu)) {
            return GilbertElliottChannel.forAverageBer(ber, GE_P_BAD, GE_MEAN_BAD_LENGTH, seed);
        }
        throw new IllegalArgumentException("Nieznany typ kanału: " + typKanalu);
    }

    /**
     * Teoretyczna średnia liczba wysłań ramki DATA dla kanału BSC
     * (przy założeniu idealnej detekcji błędów).
     */
    private static double probyTeoriaBsc(int dlugoscPliku, ErrorDetector detektor, double p) {
        int bajtySumy = (detektor.getChecksumBits() + 7) / 8;
        int bityAck = (Frame.HEADER_SIZE + bajtySumy) * 8;
        int ramek = FileSplitter.frameCount(dlugoscPliku);

        double suma = 0.0;
        for (int i = 0; i < ramek; i++) {
            int dane = Math.min(Frame.PAYLOAD_SIZE, dlugoscPliku - i * Frame.PAYLOAD_SIZE);
            int bityData = (Frame.HEADER_SIZE + dane + bajtySumy) * 8;
            suma += 1.0 / Math.pow(1.0 - p, bityData + bityAck);
        }
        return suma / ramek;
    }

    /**
     * Sumuje liczniki pojedynczego przebiegu do statystyk zbiorczych.
     */
    private static void dodaj(SimulationStats suma, SimulationStats s) {
        suma.totalBits += s.totalBits;
        suma.usefulBits += s.usefulBits;
        suma.framesSent += s.framesSent;
        suma.retransmissions += s.retransmissions;
        suma.detectedErrors += s.detectedErrors;
        suma.undetectedErrors += s.undetectedErrors;
        suma.ackBits += s.ackBits;
        suma.corruptedAcks += s.corruptedAcks;
        suma.lostFrames += s.lostFrames;
        suma.elapsedTime += s.elapsedTime;
    }
}