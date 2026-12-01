import Detection.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays; // <-- DODANY IMPORT dla Arrays.copyOfRange

public class Main {
    public static void main(String[] args) throws Exception {
        byte[] dane = Files.readAllBytes(Path.of("dane.txt"));

        if (dane.length > Frame.PAYLOAD_SIZE) {
            System.out.println("Błąd: plik ma " + dane.length + " B, a pojedyncza ramka mieści maks. "
                    + Frame.PAYLOAD_SIZE + " B.");
            return;
        }

        System.out.println("MAPA BITÓW RAMKI DATA (wczytano " + dane.length + " B z pliku):");
        System.out.println("TYP: 0-7 | NR SEKW.: 8-23 | DŁUGOŚĆ: 24-31 | DANE: 32-455 | SUMA: 456-463\n");

        ErrorDetector[] detektory = { new ParityDetector(), new Crc8Detector() };

        String[] nazwy = {
                "brak błędu",
                "1 bit (dane)",
                "2 bity",
                "3 bity",
                "1 bit w polu TYP",
                "1 bit w dopełnieniu",
                "1 bit w sumie kontrolnej",
                "seria 8 bitów",
                "2 bity odległe o 127"
        };

        int[][] pozycje = {
                {},
                {100},
                {100, 200},
                {100, 200, 300},
                {7},
                {300},
                {460},
                {200, 201, 202, 203, 204, 205, 206, 207},
                {40, 167}
        };

        // ZMIANA: dodana 5. kolumna "Odebrany tekst" i poszerzona linia oddzielająca
        System.out.printf("%-12s | %-25s | %-14s | %-10s | %s%n",
                "Kod", "Scenariusz", "Zmienione bity", "Wynik", "Odebrany tekst");
        System.out.println("-".repeat(95));

        for (ErrorDetector detektor : detektory) {
            for (int i = 0; i < nazwy.length; i++) {
                testuj(dane, detektor, nazwy[i], pozycje[i]);
            }
            System.out.println("-".repeat(95));
        }
    }

    private static void testuj(byte[] dane, ErrorDetector detektor, String scenariusz, int... bity) {
        // 1. Nadawca buduje ramkę i dokleja sumę kontrolną
        Frame ramka = new Frame(Frame.DATA, 0, dane);
        byte[] wyslane = ramka.toBytes(detektor);

        // 2. Kanał psuje wskazane bity na kopii ramki
        Channel kanal = new ManualErrorChannel(bity);
        byte[] odebrane = kanal.transmit(wyslane);

        // 3. Odbiornik sprawdza sumę kontrolną (null = wykryto błąd)
        Frame wynik = Frame.fromBytes(odebrane, detektor);
        int roznice = Channel.countDifferingBits(wyslane, odebrane);

        // 4. Ocena wyniku
        String werdykt;
        if (roznice == 0 && wynik != null) {
            werdykt = "OK";
        } else if (roznice > 0 && wynik == null) {
            werdykt = "WYKRYTO";
        } else if (roznice > 0) {
            werdykt = "NIEWYKRYTY";
        } else {
            werdykt = "BŁĄD IMPLEMENTACJI";
        }

        // 5. <-- TUTAJ WKLEJONE 3 LINIJKI (podgląd surowych bajtów ładunku)
        int len = Math.min(odebrane[3] & 0xFF, Frame.PAYLOAD_SIZE);
        byte[] suroweDane = Arrays.copyOfRange(odebrane, Frame.HEADER_SIZE, Frame.HEADER_SIZE + len);
        String odebranyTekst = new String(suroweDane).replaceAll("\\p{Cntrl}", "?");

        // ZMIANA: dopisany odebranyTekst jako ostatni argument printf
        System.out.printf("%-12s | %-25s | %-14d | %-10s | %s%n",
                detektor.getName(), scenariusz, roznice, werdykt, odebranyTekst);
    }
}