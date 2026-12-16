package app;

import arq.*;
import channel.*;
import frame.*;

import Detection.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/*
  Demonstracja Go-Back-N i Selective Repeat krok po kroku - obok siebie.

  Wysyłamy plik z 10 ramek ("Ramka 0: ...", ..., "Ramka 9: ..."), czyli numery
  sekwencyjne 0..7 zawijają się: ramki #8 i #9 mają numery 0 i 1.
  W każdym scenariuszu TEN SAM układ błędów przechodzi najpierw przez GBN, potem przez SR:

    1. Bez błędów                     - GBN (okno 7) wysyła bez przerwy, SR (okno 4) czeka co 4 ramki
    2. Uszkodzona ramka DATA (#2)     - GBN cofa się i powtarza #2..#7 (odbiorca wyrzucił #3..#7,
                                        choć były dobre), SR powtarza tylko #2 (#3..#5 czekają w buforze)
    3. Uszkodzony ACK ramki #2        - obaj nadawcy dostają timeout #2, zanim dojdzie następny ACK
                                        (timeout = dokładnie czas odpowiedzi). GBN cofa się, ale ACK 4
                                        (skumulowany) od razu potwierdza #2 i #3 - #3 już nie jest
                                        powtarzana, okno skacze do przodu. SR powtarza tylko #2,
                                        odbiorca rozpoznaje ją jako duplikat.
    4. Giną 4 pierwsze ACK-i          - odbiorca dostaje stare ramki 0..3 drugi raz i musi je odróżnić
                                        od nowych - dlatego okno GBN <= 7, a okno SR <= 4
                                        (GBN: ACK skumulowany ramki #4 potwierdza naraz #0..#4)
    5. Prawdziwy kanał BSC            - losowe błędy w obie strony, jak w eksperymencie
  Na początku legenda (wypiszLegende(): linie logu + pola wyników ze wspólnej klasy app.Legenda),
  na końcu tabela podsumowująca wszystkie scenariusze.

  Uruchomienie: java -cp out app.SlidingWindowDemo

  Jak czytać log (wypisuje go sam protokół, setVerbose(true)):
    [t=   1392] wysyłam #3 (seq 3)   | odbiorca (t=2856): przyjęta -> ACK 4
       t = chwila rozpoczęcia wysyłania (w czasach bitu),  #3 = indeks ramki w pliku,
       seq 3 = numer w nagłówku (indeks mod 8),  po "|" - co zrobi odbiorca, gdy ramka do niego dotrze.
    [t=   2504]   nadawca: ACK 1 -> potwierdzone #0, okno #1..#7
       wcięte linie = nadawca obsługuje odpowiedź, która właśnie do niego doszła.
  Uwaga na znaczenie ACK: w GBN "ACK 4" = "mam wszystko przed 4, czekam na 4" (skumulowany),
  w SR "ACK 4" = "mam ramkę numer 4" (pojedynczy).

  Własny scenariusz: dopisz w main() wywołanie scenariusz(...). Kanały podajemy jako
  () -> new ScriptedChannel().psuj(...), bo każdy protokół musi dostać NOWY kanał
  (ScriptedChannel liczy przesłania). Numeracja bitów jak w StopAndWaitDemo:
  ramka DATA - 0-31 nagłówek, od 32 dane (bitDanych(bajt, bit)); ACK/NACK - 8-23 numer, 32-39 suma.
*/
public class SlidingWindowDemo {

    private static final int RAMEK = 10;
    private static final List<String> podsumowanie = new ArrayList<>();

    public static void main(String[] args) {
        byte[] plik = przygotujPlik();
        ErrorDetector crc = new Crc8Detector();

        System.out.println("Plik do wysłania (" + plik.length + " B, " + RAMEK + " ramek po "
                + Frame.PAYLOAD_SIZE + " B, numery 0..7 zawijają się):");
        wypiszPlik(plik);
        wypiszLegende();

        scenariusz("1. Bez błędów", plik, crc,
                ScriptedChannel::new, ScriptedChannel::new);

        // 3. przesłanie DATA = ramka #2 (pierwsze wysłanie): 1 bit w danych
        scenariusz("2. Uszkodzona ramka DATA #2", plik, crc,
                () -> new ScriptedChannel().psuj(3, bitDanych(10, 7)), ScriptedChannel::new);

        // 3. odpowiedź = odpowiedź na ramkę #2: 1 bit w numerze
        scenariusz("3. Uszkodzony ACK ramki #2", plik, crc,
                ScriptedChannel::new, () -> new ScriptedChannel().psuj(3, 23));

        // odpowiedzi na ramki #0..#3 - wszystkie uszkodzone
        scenariusz("4. Giną ACK-i ramek #0..#3 (odbiorca dostaje stare ramki drugi raz)", plik, crc,
                ScriptedChannel::new,
                () -> new ScriptedChannel().psuj(1, 23).psuj(2, 23).psuj(3, 23).psuj(4, 23));

        scenariusz("5. Kanał BSC, p = 0.002, CRC-8 (losowe błędy w obie strony)", plik, crc,
                () -> new BscChannel(0.002, 5), () -> new BscChannel(0.002, 6));

        System.out.println();
        System.out.println("=".repeat(100));
        System.out.println("PODSUMOWANIE (wysłane = ramki DATA łącznie z powtórkami, czas w czasach bitu)");
        System.out.println("=".repeat(100));
        System.out.printf("%-48s | %-22s | %-22s%n", "Scenariusz", "Go-Back-N (okno 7)", "Selective Repeat (okno 4)");
        System.out.printf("%-48s | %-22s | %-22s%n", "", "wysłane  czas   plik", "wysłane  czas   plik");
        System.out.println("-".repeat(100));
        podsumowanie.forEach(System.out::println);
    }

    private static void scenariusz(String tytul, byte[] plik, ErrorDetector detektor,
                                   Supplier<Channel> wPrzod, Supplier<Channel> wTyl) {
        System.out.println();
        System.out.println("#".repeat(100));
        System.out.println(tytul + "   [kod: " + detektor.getName() + "]");
        System.out.println("#".repeat(100));

        GoBackN gbn = new GoBackN(wPrzod.get(), wTyl.get(), detektor);
        gbn.setVerbose(true);
        String g = uruchom("GO-BACK-N (okno " + gbn.getWindowSize() + ")", gbn, plik);

        SelectiveRepeat sr = new SelectiveRepeat(wPrzod.get(), wTyl.get(), detektor);
        sr.setVerbose(true);
        String s = uruchom("SELECTIVE REPEAT (okno " + sr.getWindowSize() + ")", sr, plik);

        podsumowanie.add(String.format("%-48s | %s | %s",
                tytul.length() > 48 ? tytul.substring(0, 45) + "..." : tytul, g, s));
    }

    // Jeden przebieg z logiem; zwraca skrót do tabeli podsumowania
    private static String uruchom(String naglowek, ArqProtocol arq, byte[] plik) {
        System.out.println();
        System.out.println("--- " + naglowek + " " + "-".repeat(Math.max(0, 94 - naglowek.length())));
        SimulationStats s = arq.transmit(plik);
        boolean ok = arq.isFileCorrect(plik);

        if (!ok) {
            System.out.println("--- Odbiorca złożył:");
            wypiszPlik(arq instanceof GoBackN g ? g.getReceivedData() : ((SelectiveRepeat) arq).getReceivedData());
        }
        System.out.println("--- Plik poprawny: " + (ok ? "TAK" : "NIE")
                + " | wysłane DATA: " + s.framesSent + " (retransmisje: " + s.retransmissions + ")"
                + " | wykryte: " + s.detectedErrors + " | niewykryte: " + s.undetectedErrors
                + " | zepsute ACK/NACK: " + s.corruptedAcks + " | zgubione: " + s.lostFrames);
        System.out.printf(Locale.US, "--- Czas: %d czasów bitu (D = %d) | przepustowość: %.3f | efektywność: %.3f%n",
                s.elapsedTime, ArqProtocol.DEFAULT_PROPAGATION_DELAY, s.throughput(), s.efficiency());

        return String.format("%7d %6d   %-4s ", s.framesSent, s.elapsedTime, ok ? "OK" : "ZŁY");
    }

    // Legenda logu GBN/SR + wspólna legenda pól wyników (klasa Legenda) + kolumny tabeli
    private static void wypiszLegende() {
        Legenda.wypiszNaglowek("LEGENDA - log przebiegu Go-Back-N i Selective Repeat");
        Legenda.pole("[t=   1392]",       "chwila zdarzenia w czasach bitu (zegar nadawcy)");
        Legenda.pole("wysyłam #3 (seq 3)", "nadawca wysyła ramkę: #3 = numer ramki w pliku (0, 1, 2, ...),");
        Legenda.pole("",                  "seq 3 = numer w nagłówku = #3 mod 8 (ramka #8 ma seq 0)");
        Legenda.pole("[powtórka 1]",      "to wysłanie jest retransmisją (która z kolei)");
        Legenda.pole("| odbiorca (t=..)", "co zrobi odbiorca, gdy ramka do niego dotrze (o tej chwili):");
        Legenda.podpole("przyjęta",                        "dane zapisane do pliku");
        Legenda.podpole("przyjęta do bufora (brakuje #k)", "SR: ramka poza kolejnością odłożona, czeka na #k");
        Legenda.podpole("oddaję do pliku #a..#b",          "SR: brakująca doszła, bufor trafia do pliku");
        Legenda.podpole("uszkodzona -> NACK",              "błąd wykryty (kod albo nagłówek)");
        Legenda.podpole("czekam na seq s, wyrzucam",       "GBN: ramka poza kolejnością - odrzucona");
        Legenda.podpole("duplikat (już oddana)",           "SR: ramka przyjęta wcześniej, zgubił się ACK");
        Legenda.pole("  nadawca: ...",    "(wcięte) nadawca obsługuje odpowiedź, która właśnie doszła:");
        Legenda.podpole("potwierdzone #a..#b, okno #c..#d", "co potwierdzono i które ramki wolno mieć w drodze");
        Legenda.podpole("odpowiedź uszkodzona - ignoruję",  "ACK/NACK doszedł przekłamany");
        Legenda.pole("TIMEOUT ramki #k",  "potwierdzenie #k nie przyszło na czas -> GBN: cofa się do #k i wysyła");
        Legenda.pole("",                  "wszystko od nowa; SR: powtarza tylko #k");
        Legenda.pole("ACK s",             "GBN: \"mam wszystko przed s, czekam na s\" (skumulowany)");
        Legenda.pole("",                  "SR:  \"mam ramkę o numerze s\" (pojedynczy)");
        Legenda.wypiszPolaWynikow();
        Legenda.pole("tabela na końcu",   "wysłane = wysłane DATA z powtórkami, czas = Czas, plik = Plik poprawny");
    }

    // 10 ramek, każda wypełniona dokładnie do 53 B, żeby jedna linia tekstu = jedna ramka
    private static byte[] przygotujPlik() {
        String[] linie = {
                "Ramka 0: Ala ma kota.",
                "Ramka 1: Kot ma Ale.",
                "Ramka 2: Ala lubi kota.",
                "Ramka 3: Kot lubi mleko.",
                "Ramka 4: Mleko jest w misce.",
                "Ramka 5: Miska stoi w kuchni.",
                "Ramka 6: Kuchnia jest duza.",
                "Ramka 7: Ostatni numer 3-bitowy.",
                "Ramka 8: Numer seq znowu 0.",
                "Ramka 9: Numer seq znowu 1."
        };
        StringBuilder sb = new StringBuilder();
        for (String l : linie) {
            sb.append(String.format("%-" + Frame.PAYLOAD_SIZE + "s", l));   // dopełnia spacjami do 53 znaków
        }
        return sb.toString().getBytes(StandardCharsets.US_ASCII);
    }

    // Wypisuje plik po 53 B (po jednej ramce w linii)
    private static void wypiszPlik(byte[] plik) {
        if (plik.length == 0) {
            System.out.println("    (pusty)");
        }
        for (int od = 0; od < plik.length; od += Frame.PAYLOAD_SIZE) {
            int dlugosc = Math.min(Frame.PAYLOAD_SIZE, plik.length - od);
            String tekst = new String(plik, od, dlugosc, StandardCharsets.ISO_8859_1)
                    .replaceAll("[^\\x20-\\x7E]", "?");
            System.out.println("    \"" + tekst.stripTrailing() + "\"");
        }
    }

    // Numer bitu w ramce DATA: bajt danych nr 'bajt', bit 'bit' w tym bajcie (0 = najstarszy)
    private static int bitDanych(int bajt, int bit) {
        return (Frame.HEADER_SIZE + bajt) * 8 + bit;
    }
}
