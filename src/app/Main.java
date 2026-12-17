package app;

import channel.*;
import frame.*;

import Detection.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/*

  Uruchomienie: java -cp out app.Main   (z głównego folderu projektu, czyta dane.txt)

  Przebieg dla każdego kodu (parzystość, CRC-8) i każdego scenariusza:
    1. Frame.toBytes        - nadawca buduje ramkę DATA z danymi i sumą kontrolną,
    2. ManualErrorChannel   - kanał odwraca DOKŁADNIE wskazane bity (bez losowości),
    3. Frame.fromBytes/check - odbiorca sprawdza ramkę i mówi, kto wykrył błąd,
    4. wypisanie wiersza tabeli: ile bitów zmieniono, werdykt, co odbiorca przyjął.

  Części pliku:
    wczytajDane()   - skąd biorą się dane (dane.txt albo tekst domyślny, maks. 53 B),
    wypiszLegende() - przed tabelą: co znaczą kolumny i werdykty,
    mapaBitow()     - które numery bitów należą do którego pola ramki,
    scenariusze()   - lista testów: CO psujemy (pozycje liczone względem pól ramki),
    testuj()        - JAK testujemy jeden scenariusz (kroki 1-4 powyżej).

  Żeby dodać własny scenariusz: dopisz lista.add(new Scenariusz("nazwa", bit1, bit2...))
  w scenariusze(). Numer bitu = bajt * 8 + pozycja w bajcie (0 = najstarszy bit).
*/
public class Main {
    private static final Path PLIK_DANYCH = Path.of("dane.txt");   // ścieżka względna = folder, z którego uruchamiamy

    // Używany, gdy nie ma pliku dane.txt. Ma ponad 16 B, żeby zmieścił się
    // scenariusz "2 bity odległe o 127" (oba bity muszą trafić w dane).
    private static final String TEKST_DOMYSLNY = "Ala ma kota, a kot ma Alę.";

    public static void main(String[] args) {
        byte[] dane = wczytajDane();

        ErrorDetector[] detektory = { new ParityDetector(), new Crc8Detector() };

        // Mapa bitów zależy od długości danych i rozmiaru sumy kontrolnej, więc liczymy ją dla każdego kodu
        System.out.println("\nMAPA BITÓW RAMKI DATA (" + dane.length + " B danych, dopełnienie nie jest wysyłane):");
        for (ErrorDetector detektor : detektory) {
            System.out.printf("  %-11s %s%n", detektor.getName() + ":", mapaBitow(dane.length, detektor));
        }
        if (dane.length == 0) {
            System.out.println("Brak danych - pomijam scenariusze z błędami w polu DANE.");
        } else if (dane.length < MIN_DANYCH_DLA_127) {
            System.out.println("Dane krótsze niż " + MIN_DANYCH_DLA_127 + " B - pomijam scenariusz "
                    + "\"2 bity odległe o 127\" (oba bity muszą trafić w dane).");
        }
        wypiszLegende();
        System.out.println();

        System.out.printf("%-12s | %-42s | %-14s | %-18s | %s%n",
                "Kod", "Scenariusz [bity]", "Zmienione bity", "Wynik", "Tekst przyjęty przez odbiorcę");
        System.out.println("-".repeat(125));

        for (ErrorDetector detektor : detektory) {
            for (Scenariusz s : scenariusze(dane.length, detektor)) {
                testuj(dane, detektor, s.nazwa() + " " + opisBitow(s.bity()), s.bity());
            }
            System.out.println("-".repeat(125));
        }
    }

    // Co znaczą kolumny tabeli i możliwe werdykty - wypisywane przed tabelą
    private static void wypiszLegende() {
        Legenda.wypiszNaglowek("LEGENDA - test detekcji: jedna ramka, kanał psuje WSKAZANE bity");
        Legenda.pole("Kod",               "kod detekcyjny, którym liczona jest suma kontrolna ramki");
        Legenda.pole("Scenariusz [bity]", "co psujemy + numery odwróconych bitów (mapa bitów powyżej);");
        Legenda.pole("",                  "[32-39] = ciąg kolejnych bitów");
        Legenda.pole("Zmienione bity",    "ile bitów ramki faktycznie różni się po przejściu przez kanał");
        Legenda.pole("Wynik",             "co stwierdził odbiorca:");
        Legenda.podpole("OK",                 "nic nie zepsuto i ramka została przyjęta");
        Legenda.podpole("WYKRYTO (kod)",      "suma kontrolna się nie zgadza - błąd złapał kod");
        Legenda.podpole("WYKRYTO (nagłówek)", "kod przepuścił, ale pola nagłówka są niespójne");
        Legenda.podpole("",                   "(np. DŁUGOŚĆ nie pasuje do liczby bajtów)");
        Legenda.podpole("NIEWYKRYTY",         "zepsuta ramka przyjęta jako poprawna");
        Legenda.podpole("BŁĄD IMPLEMENTACJI", "dobra ramka odrzucona - nie powinno się zdarzyć");
        Legenda.pole("Tekst przyjęty...", "dane, które odbiorca zapisałby do pliku; \"(odrzucona)\" = ramka");
        Legenda.pole("",                  "odrzucona; przy NIEWYKRYTY widać tu zepsute znaki ('?' = znak sterujący)");
    }

    // Scenariusz = nazwa + numery bitów, które kanał ma odwrócić
    private record Scenariusz(String nazwa, int... bity) {}

    // Najkrótsze dane, w których mieszczą się bity (początek danych + 8) i (początek danych + 8 + 127)
    private static final int MIN_DANYCH_DLA_127 = 17;

    /*
      Scenariusze z pozycjami liczonymi WZGLĘDEM PÓL RAMKI (a nie wpisanymi na stałe),
      więc trafiają tam, gdzie mówi nazwa, niezależnie od długości danych.
      Układ pól - jak w mapaBitow(): nagłówek 0-31, dane od bitu 32, za nimi suma.
    */
    private static List<Scenariusz> scenariusze(int dlugoscDanych, ErrorDetector detektor) {
        int bajtySumy = (detektor.getChecksumBits() + 7) / 8;
        int poczatekDanych = Frame.HEADER_SIZE * 8;              // 32
        int poczatekSumy = poczatekDanych + dlugoscDanych * 8;
        int ostatniBitDanych = poczatekSumy - 1;
        int srodekDanych = poczatekDanych + dlugoscDanych * 4;   // bit w połowie pola DANE
        int ostatniBitSumy = poczatekSumy + bajtySumy * 8 - 1;   // dla parzystości: właściwy bit parzystości

        List<Scenariusz> lista = new ArrayList<>();
        lista.add(new Scenariusz("brak błędu"));

        if (dlugoscDanych > 0) {
            lista.add(new Scenariusz("1 bit w danych", srodekDanych));
            lista.add(new Scenariusz("2 bity w danych", poczatekDanych, srodekDanych));
            lista.add(new Scenariusz("3 bity w danych", poczatekDanych, srodekDanych, ostatniBitDanych));
        }

        lista.add(new Scenariusz("1 bit w polu TYP", 7));             // najmłodszy bit: DATA -> ACK
        lista.add(new Scenariusz("1 bit w polu NR SEKW.", 23));       // najmłodszy bit numeru
        lista.add(new Scenariusz("1 bit w polu DŁUGOŚĆ", 31));        // najmłodszy bit długości
        lista.add(new Scenariusz("1 bit w sumie kontrolnej", ostatniBitSumy));

        if (dlugoscDanych > 0) {
            lista.add(new Scenariusz("seria 8 bitów (1. bajt danych)", zakres(poczatekDanych, 8)));
            // Parzystość przepuszcza (2 błędy), ale pole DŁUGOŚĆ nie zgadza się z liczbą
            // odebranych bajtów - błąd łapie dopiero kontrola nagłówka.
            lista.add(new Scenariusz("2 bity: DŁUGOŚĆ + dane", 31, srodekDanych));
        }

        if (dlugoscDanych >= MIN_DANYCH_DLA_127) {
            // Wielomian CRC-8 ma czynnik o okresie 127 - takiej pary CRC-8 nie wykrywa
            int a = poczatekDanych + 8;
            lista.add(new Scenariusz("2 bity odległe o 127", a, a + 127));
        }
        return lista;
    }

    // n kolejnych numerów bitów od 'od'
    private static int[] zakres(int od, int n) {
        int[] wynik = new int[n];
        for (int i = 0; i < n; i++) wynik[i] = od + i;
        return wynik;
    }

    // Czytelny zapis pozycji: [7], [32, 140], a ciąg kolejnych bitów jako [32-39]
    private static String opisBitow(int[] bity) {
        if (bity.length == 0) return "";
        boolean kolejne = bity.length > 2;
        for (int i = 1; i < bity.length; i++) {
            if (bity[i] != bity[i - 1] + 1) kolejne = false;
        }
        return kolejne
                ? "[" + bity[0] + "-" + bity[bity.length - 1] + "]"
                : Arrays.toString(bity);
    }

    /*
      Opis, które bity ramki należą do którego pola. Numer bitu = bajt * 8 + pozycja w bajcie
      (0 = najstarszy bit). Przez kanał leci: nagłówek (4 B) + dane (dlugoscDanych B) + suma.
    */
    private static String mapaBitow(int dlugoscDanych, ErrorDetector detektor) {
        int bajtySumy = (detektor.getChecksumBits() + 7) / 8;
        int poczatekDanych = Frame.HEADER_SIZE * 8;               // 32
        int poczatekSumy = poczatekDanych + dlugoscDanych * 8;
        int koniecRamki = poczatekSumy + bajtySumy * 8;           // pierwszy bit ZA ramką

        String danePole = dlugoscDanych == 0
                ? "DANE: brak"
                : "DANE: " + poczatekDanych + "-" + (poczatekSumy - 1);
        return "TYP: 0-7 | NR SEKW.: 8-23 | DŁUGOŚĆ: 24-31 | " + danePole
                + " | SUMA: " + poczatekSumy + "-" + (koniecRamki - 1)
                + "   (ramka " + koniecRamki / 8 + " B = " + koniecRamki + " bitów)";
    }

    /*
      Wczytuje dane do jednej ramki:
        - jest dane.txt  -> jego zawartość,
        - nie ma pliku   -> TEKST_DOMYSLNY (program nie wywraca się na braku pliku),
        - plik > 53 B    -> pierwsze 53 B (demonstracja działa na jednej ramce;
                            podział większych plików na ramki to osobny krok).
      Ścieżka jest względna: plik musi leżeć w folderze, z którego uruchamiany jest program.
    */
    private static byte[] wczytajDane() {
        byte[] dane;
        try {
            dane = Files.readAllBytes(PLIK_DANYCH);
            System.out.println("Wczytano " + dane.length + " B z pliku " + PLIK_DANYCH.toAbsolutePath());
        } catch (IOException e) {
            dane = TEKST_DOMYSLNY.getBytes(StandardCharsets.UTF_8);
            System.out.println("Brak pliku " + PLIK_DANYCH.toAbsolutePath()
                    + " - używam tekstu domyślnego: \"" + TEKST_DOMYSLNY + "\" (" + dane.length + " B)");
        }

        if (dane.length > Frame.PAYLOAD_SIZE) {
            System.out.println("Dane mają " + dane.length + " B, a ramka mieści maks. " + Frame.PAYLOAD_SIZE
                    + " B - do demonstracji biorę pierwsze " + Frame.PAYLOAD_SIZE + " B.");
            dane = Arrays.copyOf(dane, Frame.PAYLOAD_SIZE);
        }
        return dane;
    }

    private static void testuj(byte[] dane, ErrorDetector detektor, String scenariusz, int... bity) {
        // 1. Nadawca buduje ramkę i dokleja sumę kontrolną
        Frame ramka = new Frame(Frame.DATA, 0, dane);
        byte[] wyslane = ramka.toBytes(detektor);

        // 2. Kanał psuje wskazane bity na kopii ramki
        Channel kanal = new ManualErrorChannel(bity);
        byte[] odebrane = kanal.transmit(wyslane);

        // 3. Odbiornik sprawdza ramkę (null = wykryto błąd), a check() mówi, KTO go wykrył
        Frame wynik = Frame.fromBytes(odebrane, detektor);
        Frame.Status status = Frame.check(odebrane, detektor);
        int roznice = Channel.countDifferingBits(wyslane, odebrane);

        // 4. Ocena wyniku
        //    WYKRYTO (kod)      - suma kontrolna się nie zgodziła: zadziałał kod detekcyjny
        //    WYKRYTO (nagłówek) - kod PRZEPUŚCIŁ błąd, złapała go dopiero kontrola pól ramki
        //    NIEWYKRYTY         - błąd przepuścił i kod, i kontrola nagłówka
        String werdykt;
        if (roznice == 0) {
            werdykt = (status == Frame.Status.OK) ? "OK" : "BŁĄD IMPLEMENTACJI"; // odrzucona dobra ramka
        } else {
            werdykt = switch (status) {
                case CHECKSUM_FAIL -> "WYKRYTO (kod)";
                case INVALID_HEADER -> "WYKRYTO (nagłówek)";
                case OK -> "NIEWYKRYTY";
            };
        }

        // 5. Co faktycznie dostał odbiorca: tylko z ramki, którą przyjął.
        //    Przy NIEWYKRYTY widać tu zepsute dane przyjęte jako poprawne.
        String przyjetyTekst = (wynik == null) ? "(odrzucona)" : jakoTekst(wynik.getUsefulData());

        System.out.printf("%-12s | %-42s | %-14d | %-18s | %s%n",
                detektor.getName(), scenariusz, roznice, werdykt, przyjetyTekst);
    }

    // Bajty -> tekst do wypisania; znaki sterujące zamieniamy na '?', żeby nie psuły tabeli
    private static String jakoTekst(byte[] bajty) {
        return "\"" + new String(bajty, StandardCharsets.UTF_8).replaceAll("\\p{Cntrl}", "?") + "\"";
    }
}