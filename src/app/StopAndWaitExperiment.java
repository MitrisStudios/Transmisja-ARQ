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
import java.util.Random;

/*
  Eksperyment: cały plik przesyłany protokołem Stop-and-Wait przez kanały BSC.

  W odróżnieniu od BscExperiment (jedna ramka, sam kod detekcyjny) tu mierzymy
  CAŁY SYSTEM: retransmisje, zepsute ACK, niewykryte błędy, zgubione ramki
  i to, czy odbiorca złożył poprawny plik.

  Dla każdej kombinacji (kod, kanał zwrotny, p) robimy PRZEBIEGI powtórzeń
  z różnymi ziarnami. Te same ziarna dla obu kodów, więc porównanie jest uczciwe.

  Kanał zwrotny (ACK/NACK):
    - "BSC"       - ten sam p co kanał w przód (realistycznie),
    - "bezbledny" - ACK nigdy się nie psuje (pokazuje, ile kosztują zepsute ACK).

  Wyniki:
    - konsola: średnie z przebiegów dla każdej kombinacji,
    - wyniki/wyniki_saw.csv: jeden wiersz na każdy przebieg
      (z kolumnami elapsedTime i throughput - model czasu z ArqProtocol).

  Uruchomienie: java -cp out app.StopAndWaitExperiment

  Jak to jest zbudowane:
    main()         - pętle: kod x kanał zwrotny x p x przebieg; każdy przebieg to
                     nowy StopAndWait z dwoma BscChannel i jedno wywołanie transmit(),
    wypiszLegende() - przed tabelą: co znaczą kolumny,
    probyTeoria()  - wzór 1/(1-p)^(bity DATA + bity ACK) do porównania z symulacją,
    dodaj()        - sumuje SimulationStats przebiegów, żeby policzyć średnie.

  Co zmienić, żeby zbadać coś innego: stałe poniżej (rozmiar pliku, liczba przebiegów,
  wartości p) albo tablicę detektory w main() (np. dopisać nowy kod).
*/
public class StopAndWaitExperiment {

    private static final int RAMEK_W_PLIKU = 100;                            // 100 ramek po 53 B
    private static final int ROZMIAR_PLIKU = RAMEK_W_PLIKU * Frame.PAYLOAD_SIZE;
    private static final int PRZEBIEGI = 20;
    private static final long SEED = 12345L;
    private static final double[] WARTOSCI_P = {0.0, 0.0001, 0.0005, 0.001, 0.002, 0.005, 0.01, 0.02};
    private static final Path SCIEZKA_CSV = Path.of("wyniki", "wyniki_saw.csv");

    public static void main(String[] args) throws IOException {
        // Plik testowy: losowe bajty z ustalonym ziarnem (powtarzalny przy każdym uruchomieniu)
        byte[] plik = new byte[ROZMIAR_PLIKU];
        new Random(SEED).nextBytes(plik);

        ErrorDetector[] detektory = { new ParityDetector(), new Crc8Detector() };
        boolean[] ackBezbledne = { false, true };

        Files.createDirectories(SCIEZKA_CSV.getParent());

        System.out.println("Eksperyment Stop-and-Wait | plik " + ROZMIAR_PLIKU + " B = " + RAMEK_W_PLIKU
                + " ramek | " + PRZEBIEGI + " przebiegów na punkt | limit prób na ramkę: "
                + StopAndWait.DEFAULT_MAX_ATTEMPTS + " | opóźnienie propagacji D = "
                + StopAndWait.DEFAULT_PROPAGATION_DELAY + " czasów bitu");
        wypiszLegende();
        System.out.println();
        String naglowek = String.format("%-11s | %-9s | %-6s | %-12s | %-12s | %-11s | %-13s | %-10s | %-8s | %-8s | %s",
                "Kod", "ACK", "p", "Próby/ramkę", "Teoria", "Efektywność", "Przepustowość", "Niewykryte", "Zgubione",
                "Pliki OK", "Ukończone");
        System.out.println(naglowek);
        String linia = "-".repeat(naglowek.length());
        System.out.println(linia);

        try (PrintWriter csv = new PrintWriter(Files.newBufferedWriter(SCIEZKA_CSV, StandardCharsets.UTF_8))) {
            csv.println(SimulationStats.csvHeader()
                    + ",kanal_zwrotny,przebieg,ukonczono,plik_poprawny,wykryte_naglowkiem,proby_na_ramke,proby_teoria");

            for (ErrorDetector detektor : detektory) {
                for (boolean bezbledne : ackBezbledne) {
                    String opisAck = bezbledne ? "bezbledny" : "BSC";

                    for (double p : WARTOSCI_P) {
                        double teoria = probyTeoria(plik.length, detektor, p, bezbledne);
                        SimulationStats suma = new SimulationStats();   // zsumowane liczniki wszystkich przebiegów
                        int plikiOk = 0, ukonczone = 0;

                        for (int przebieg = 0; przebieg < PRZEBIEGI; przebieg++) {
                            BscChannel wPrzod = new BscChannel(p, SEED + 2L * przebieg);
                            BscChannel wTyl = new BscChannel(bezbledne ? 0.0 : p, SEED + 2L * przebieg + 1);
                            StopAndWait arq = new StopAndWait(wPrzod, wTyl, detektor);

                            SimulationStats s = arq.transmit(plik);
                            boolean ok = arq.isFileCorrect(plik);
                            if (ok) plikiOk++;
                            if (arq.isCompleted()) ukonczone++;
                            dodaj(suma, s);

                            csv.printf(Locale.US, "%s,%s,%d,%b,%b,%d,%.6f,%.6f%n",
                                    s.toCsvRow(), opisAck, przebieg, arq.isCompleted(), ok,
                                    arq.getDetectedByHeader(), (double) s.framesSent / RAMEK_W_PLIKU, teoria);
                        }

                        // Średnia prób na ramkę ma sens tylko, gdy wszystkie przebiegi doszły do końca
                        String proby = ukonczone == PRZEBIEGI
                                ? String.format(Locale.US, "%.3f", (double) suma.framesSent / (RAMEK_W_PLIKU * PRZEBIEGI))
                                : "-";
                        System.out.printf(Locale.US,
                                "%-11s | %-9s | %-6.4f | %-12s | %-12.3f | %-11.4f | %-13.4f | %-10.2f | %-8.2f | %-8s | %s%n",
                                detektor.getName(), opisAck, p, proby, teoria, suma.efficiency(), suma.throughput(),
                                (double) suma.undetectedErrors / PRZEBIEGI, (double) suma.lostFrames / PRZEBIEGI,
                                plikiOk + "/" + PRZEBIEGI, ukonczone + "/" + PRZEBIEGI);
                    }
                    System.out.println(linia);
                }
            }
        }

        System.out.println("Zapisano wyniki do pliku: " + SCIEZKA_CSV.toAbsolutePath());
    }

    // Legenda kolumn tabeli - wypisywana przed wynikami (wspólne kolumny w app.Legenda)
    private static void wypiszLegende() {
        Legenda.wypiszNaglowek("LEGENDA - cały plik przesłany Stop-and-Wait, " + PRZEBIEGI
                + " przebiegów na wiersz (wartości średnie)");
        Legenda.pole("Kod",     "kod detekcyjny w ramkach DATA i ACK/NACK");
        Legenda.pole("ACK",     "kanał zwrotny: BSC = ACK/NACK psuje się z tym samym p,");
        Legenda.pole("",        "bezbledny = ACK nigdy się nie psuje (koszt samych błędów DATA)");
        Legenda.pole("p",       "BER kanału - prawdopodobieństwo przekłamania każdego bitu");
        Legenda.pole("Teoria",  "Próby/ramkę ze wzoru 1 / (1-p)^(bity DATA + bity ACK)");
        Legenda.pole("",        "= 1 / P(DATA i ACK przeszły bez przekłamania)");
        Legenda.wypiszKolumnyProtokolow(RAMEK_W_PLIKU, PRZEBIEGI);
    }

    /*
      Teoretyczna średnia liczba wysłań ramki DATA.
      Wymiana jest udana, gdy ani ramka DATA, ani ACK nie dostały żadnego przekłamania:
        P = (1-p)^(bity DATA + bity ACK)     (przy bezbłędnym ACK: (1-p)^(bity DATA))
      Średnia liczba prób = 1/P. Liczymy dla każdej ramki osobno (ostatnia może być krótsza)
      i uśredniamy. Pomijamy niewykryte błędy, więc przy słabym kodzie i dużym p
      symulacja wyjdzie poniżej teorii - zepsuta ramka przyjęta jako dobra nie wywołuje retransmisji.
    */
    private static double probyTeoria(int dlugoscPliku, ErrorDetector detektor, double p, boolean ackBezbledne) {
        int bajtySumy = (detektor.getChecksumBits() + 7) / 8;
        int bityAck = ackBezbledne ? 0 : (Frame.HEADER_SIZE + bajtySumy) * 8;
        int ramek = FileSplitter.frameCount(dlugoscPliku);
        double suma = 0;
        for (int i = 0; i < ramek; i++) {
            int dane = Math.min(Frame.PAYLOAD_SIZE, dlugoscPliku - i * Frame.PAYLOAD_SIZE);
            int bityData = (Frame.HEADER_SIZE + dane + bajtySumy) * 8;
            suma += 1.0 / Math.pow(1.0 - p, bityData + bityAck);
        }
        return suma / ramek;
    }

    // Dodaje liczniki jednego przebiegu do sumy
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
        suma.elapsedTime += s.elapsedTime;   // bez tego suma.throughput() byłoby 0
    }
}
