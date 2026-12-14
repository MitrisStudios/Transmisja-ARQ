package app;

import arq.*;
import channel.*;
import frame.*;

import Detection.*;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/*
  Demonstracja Stop-and-Wait krok po kroku.

  Wysyłamy krótki plik: 4 ramki, każda z czytelnym tekstem ("Ramka 0: ...").
  Błędy wstawiamy W KONKRETNYCH MOMENTACH (np. "druga ramka DATA", "drugi ACK"),
  żeby każdy scenariusz pokazywał dokładnie jedno zjawisko:

    1. Bez błędów                         - podstawowy rytm: DATA -> ACK -> następna
    2. Uszkodzona ramka DATA              - odbiorca wysyła NACK, nadawca powtarza
    3. Uszkodzony ACK                     - nadawca powtarza, odbiorca rozpoznaje DUPLIKAT
    4. Niewykryty błąd w danych           - parzystość przepuszcza 2 błędy, CRC-8 nie
    5. NACK zamieniony w ACK              - przy numeracji 0/1 giną DWIE ramki
    6. Prawdziwy kanał BSC                - losowe błędy, jak w eksperymencie

  Uruchomienie: java -cp out app.StopAndWaitDemo

  Jak to jest zbudowane:
    main()            - definicje scenariuszy: kod + kanał w przód + kanał zwrotny,
    scenariusz()      - uruchamia ArqSystem z logiem (setVerbose) i wypisuje podsumowanie,
    przygotujPlik()   - 4 linie tekstu, każda dopełniona do 53 B = dokładnie jedna ramka,
    ScriptedChannel   - kanał psujący bity tylko przy wybranym przesłaniu
                        (psuj(2, 23) = przy 2. przesłaniu przez ten kanał odwróć bit 23).
  Log kroków (próba, ACK/NACK, duplikat, zgubiona ramka) wypisuje sam ArqSystem.

  Własny scenariusz: dopisz w main() wywołanie scenariusz(...) z własnym ScriptedChannel.
  Bity ramki DATA: 0-31 nagłówek, od 32 dane (pomocniczo bitDanych(bajt, bit)), na końcu suma.
  Bity ramki ACK/NACK: 0-7 typ, 8-23 numer, 24-31 długość, 32-39 suma.
*/
public class StopAndWaitDemo {

    private static final int RAMEK = 4;

    public static void main(String[] args) {
        byte[] plik = przygotujPlik();
        ErrorDetector crc = new Crc8Detector();
        ErrorDetector parzystosc = new ParityDetector();

        System.out.println("Plik do wysłania (" + plik.length + " B, " + RAMEK + " ramki po "
                + Frame.PAYLOAD_SIZE + " B):");
        wypiszPlik(plik);

        scenariusz("1. Bez błędów", plik, crc,
                new ScriptedChannel(), new ScriptedChannel());

        // 2. wysłanie DATA (ramka 1, pierwsza próba): 1 bit w danych
        scenariusz("2. Uszkodzona ramka DATA -> NACK -> retransmisja", plik, crc,
                new ScriptedChannel().psuj(2, bitDanych(10, 7)), new ScriptedChannel());

        // 2. odpowiedź (ACK dla ramki 1): 1 bit w numerze sekwencyjnym
        scenariusz("3. Uszkodzony ACK -> retransmisja -> duplikat", plik, crc,
                new ScriptedChannel(), new ScriptedChannel().psuj(2, 23));

        // 1. wysłanie DATA: 2 bity w jednym bajcie danych, 'a' (0110 0001) -> 'b' (0110 0010)
        int[] aNaB = { bitDanych(14, 6), bitDanych(14, 7) };
        scenariusz("4a. Dwa błędy w danych - PARZYSTOŚĆ", plik, parzystosc,
                new ScriptedChannel().psuj(1, aNaB), new ScriptedChannel());
        scenariusz("4b. Te same dwa błędy - CRC-8", plik, crc,
                new ScriptedChannel().psuj(1, aNaB), new ScriptedChannel());

        // Ramka 1 psuje się (NACK), a w NACK-u 2 bity pola TYP: 0000 0010 (NACK) -> 0000 0001 (ACK).
        // Dwa błędy - parzystość tego nie widzi.
        scenariusz("5. NACK zamieniony w ACK (parzystość)", plik, parzystosc,
                new ScriptedChannel().psuj(2, bitDanych(10, 7)),
                new ScriptedChannel().psuj(2, 6, 7));

        scenariusz("6. Kanał BSC, p = 0.003, CRC-8 (losowe błędy w obie strony)", plik, crc,
                new BscChannel(0.003, 2), new BscChannel(0.003, 3));
    }

    private static void scenariusz(String tytul, byte[] plik, ErrorDetector detektor,
                                   Channel wPrzod, Channel wTyl) {
        System.out.println();
        System.out.println("=".repeat(90));
        System.out.println(tytul + "   [kod: " + detektor.getName() + "]");
        System.out.println("=".repeat(90));

        ArqSystem arq = new ArqSystem(wPrzod, wTyl, detektor);
        arq.setVerbose(true);
        SimulationStats s = arq.transmit(plik);

        System.out.println("--- Odbiorca złożył:");
        wypiszPlik(arq.getReceivedData());
        System.out.println("--- Plik poprawny: " + (arq.isFileCorrect(plik) ? "TAK" : "NIE")
                + " | wysłane DATA: " + s.framesSent + " (retransmisje: " + s.retransmissions + ")"
                + " | wykryte: " + s.detectedErrors + " | niewykryte: " + s.undetectedErrors
                + " | zepsute ACK/NACK: " + s.corruptedAcks + " | zgubione: " + s.lostFrames);
    }

    // 4 ramki, każda wypełniona dokładnie do 53 B, żeby jedna linia tekstu = jedna ramka
    private static byte[] przygotujPlik() {
        String[] linie = {
                "Ramka 0: Ala ma kota.",
                "Ramka 1: Kot ma Ale.",
                "Ramka 2: Ala lubi kota.",
                "Ramka 3: Kot lubi mleko."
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
                    .replaceAll("[^\\x20-\\x7E]", "?");                       // nieczytelne bajty jako '?'
            System.out.println("    \"" + tekst.stripTrailing() + "\"");
        }
    }

    // Numer bitu w ramce DATA: bajt danych nr 'bajt', bit 'bit' w tym bajcie (0 = najstarszy)
    private static int bitDanych(int bajt, int bit) {
        return (Frame.HEADER_SIZE + bajt) * 8 + bit;
    }

    /*
      Kanał "ze scenariuszem": psuje wskazane bity tylko przy wybranych wywołaniach transmit().
      psuj(2, 23) = przy DRUGIM przesłaniu przez ten kanał odwróć bit 23.
      Pozostałe przesłania przechodzą bez zmian.
    */
    private static class ScriptedChannel implements Channel {
        private final Map<Integer, int[]> bledy = new HashMap<>();
        private int licznik = 0;

        ScriptedChannel psuj(int ktorePrzeslanie, int... bity) {
            bledy.put(ktorePrzeslanie, bity);
            return this;
        }

        @Override
        public byte[] transmit(byte[] data) {
            licznik++;
            byte[] wynik = data.clone();
            for (int bit : bledy.getOrDefault(licznik, new int[0])) {
                Channel.flipBit(wynik, bit);
            }
            if (bledy.containsKey(licznik)) {
                System.out.println("      [kanał odwraca bity " + java.util.Arrays.toString(bledy.get(licznik)) + "]");
            }
            return wynik;
        }
    }
}
