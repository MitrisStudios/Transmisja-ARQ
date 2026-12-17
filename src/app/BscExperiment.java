package app;

import arq.*;
import channel.*;
import frame.*;

import Detection.*;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Eksperyment symulacyjny dla kanału BSC (zadanie B2.2).
 * Bada skuteczność detekcji kodów dla różnych wartości BER (p)
 * i zapisuje wyniki w konsoli oraz w pliku CSV.
 */
public class BscExperiment {

    private static final String WIADOMOSC = "Ala ma kota";
    private static final int PROBY = 200_000;
    private static final long SEED = 12345L;
    private static final double[] WARTOSCI_P = {0.0001, 0.001, 0.005, 0.01, 0.02, 0.05, 0.1};
    private static final Path SCIEZKA_CSV = Path.of("wyniki", "wyniki_bsc.csv");

    public static void main(String[] args) throws IOException {
        byte[] dane = WIADOMOSC.getBytes(StandardCharsets.UTF_8);
        ErrorDetector[] detektory = { new ParityDetector(), new Crc8Detector() };

        Files.createDirectories(SCIEZKA_CSV.getParent());

        System.out.println("Eksperyment BSC | Wiadomość: \"" + WIADOMOSC + "\" (" + dane.length + " B) | Próby N = " + PROBY);
        wypiszLegende();
        System.out.println();
        System.out.printf("%-11s | %-7s | %-4s | %-10s | %-10s | %-12s | %-12s%n",
                "Detektor", "p", "n", "OK (sym.)", "OK (teor.)", "Niewykr. cał.", "Niewykr./błędne");
        System.out.println("-".repeat(82));

        try (PrintWriter csv = new PrintWriter(Files.newBufferedWriter(SCIEZKA_CSV, StandardCharsets.UTF_8))) {
            csv.println("detektor,p,n_bitow,proby,ok,wykryte,niewykryte,ok_teoria,niewykryte_odsetek,niewykryte_wsrod_blednych");

            for (ErrorDetector detektor : detektory) {
                for (double p : WARTOSCI_P) {
                    SimulationStats stats = uruchomDlaParametrow(dane, detektor, p);

                    int n = (int) (stats.totalBits / stats.framesSent);
                    int ok = stats.framesSent - stats.detectedErrors - stats.undetectedErrors;
                    int bledne = stats.detectedErrors + stats.undetectedErrors;

                    double okOdsetek = (double) ok / stats.framesSent;
                    double okTeoria = Math.pow(1.0 - p, n);
                    double niewykryteOdsetek = stats.undetectedRate();
                    double niewykryteWsrodBlednych = bledne == 0 ? 0.0 : (double) stats.undetectedErrors / bledne;

                    System.out.printf(Locale.US,
                            "%-11s | %-7.4f | %-4d | %-10.4f | %-10.4f | %-12.5f | %-12.5f%n",
                            detektor.getName(), p, n, okOdsetek, okTeoria, niewykryteOdsetek, niewykryteWsrodBlednych);

                    csv.printf(Locale.US,
                            "%s,%s,%d,%d,%d,%d,%d,%.6f,%.6f,%.6f%n",
                            detektor.getName(), p, n, stats.framesSent,
                            ok, stats.detectedErrors, stats.undetectedErrors,
                            okTeoria, niewykryteOdsetek, niewykryteWsrodBlednych);
                }
                System.out.println("-".repeat(82));
            }
        }

        System.out.println("Zapisano wyniki eksperymentu do pliku: " + SCIEZKA_CSV.toAbsolutePath());
    }

    /**
     * Legenda kolumn tabeli - wypisywana przed wynikami.
     */
    private static void wypiszLegende() {
        Legenda.wypiszNaglowek("LEGENDA - ta sama ramka wysłana " + PROBY + " razy przez kanał BSC (bez protokołu ARQ)");
        Legenda.pole("Detektor",        "kod detekcyjny dołączony do ramki");
        Legenda.pole("p",               "BER kanału - prawdopodobieństwo przekłamania każdego bitu");
        Legenda.pole("n",               "długość ramki w bitach (nagłówek + dane + suma kontrolna)");
        Legenda.pole("OK (sym.)",       "odsetek ramek, które przeszły bez ŻADNEGO przekłamania (symulacja)");
        Legenda.pole("OK (teor.)",      "to samo ze wzoru (1-p)^n - powinno być bliskie OK (sym.)");
        Legenda.pole("Niewykr. cał.",   "niewykryte / wszystkie wysłane ramki - jak często do odbiorcy");
        Legenda.pole("",                "trafia zepsuta ramka przyjęta jako dobra");
        Legenda.pole("Niewykr./błędne", "niewykryte / ramki z przekłamaniem - jaką część błędów kod");
        Legenda.pole("",                "przepuszcza (0 = łapie wszystko; resztę błędów odrzuca kod albo kontrola nagłówka)");
    }

    private static SimulationStats uruchomDlaParametrow(byte[] dane, ErrorDetector detektor, double p) {
        Frame ramka = new Frame(Frame.DATA, 0, dane);
        byte[] wyslane = ramka.toBytes(detektor);
        int n = wyslane.length * 8;

        SimulationStats stats = new SimulationStats();
        stats.detector = detektor.getName();
        stats.p = p;
        stats.protocol = "BSC-1ramka";

        BscChannel kanal = new BscChannel(p, SEED);

        for (int t = 0; t < PROBY; t++) {
            byte[] odebrane = kanal.transmit(wyslane);
            stats.framesSent++;
            stats.totalBits += n;

            int roznice = Channel.countDifferingBits(wyslane, odebrane);
            Frame wynik = Frame.fromBytes(odebrane, detektor);

            if (roznice > 0 && wynik == null) {
                stats.detectedErrors++;
            } else if (roznice > 0) {
                stats.undetectedErrors++;
            }
        }

        return stats;
    }
}
