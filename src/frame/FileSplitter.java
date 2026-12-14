package frame;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/*
  Dzielenie pliku na ramki DATA i składanie go z powrotem.

  Podział: kolejne kawałki po Frame.PAYLOAD_SIZE (53) bajtów, ostatni może być krótszy.
           Pusty plik daje 0 ramek (nigdy nie tworzymy pustej ramki).
           Liczba ramek = ceil(długość / 53).

  Numeracja: klasyczna dla Stop-and-Wait - na zmianę 0, 1, 0, 1, ...
             Odbiorca rozpoznaje po niej duplikat (ta sama ramka wysłana ponownie,
             bo zgubił się ACK).

  Przykład: plik 120 B -> ramka seq 0: bajty 0-52 (53 B)
                          ramka seq 1: bajty 53-105 (53 B)
                          ramka seq 0: bajty 106-119 (14 B)

  ROLA W PROJEKCIE:
    split()       - używa go ArqSystem.transmit() na samym początku: plik -> kolejka ramek do wysłania,
    join()        - odwrotność split(); ArqSystem składa plik na bieżąco (dopisuje dane każdej
                    przyjętej ramki), więc join() służy do składania z gotowej listy ramek
                    i do sprawdzania kolejności numerów,
    frameCount()  - liczba ramek bez tworzenia ich; używa StopAndWaitExperiment do wzoru teoretycznego.
*/
public final class FileSplitter {

    private FileSplitter() {} // tylko metody statyczne

    // Plik -> lista ramek DATA z numerami 0, 1, 0, 1, ...
    public static List<Frame> split(byte[] plik) {
        if (plik == null) {
            throw new IllegalArgumentException("Plik nie może być null.");
        }
        List<Frame> ramki = new ArrayList<>();
        for (int od = 0; od < plik.length; od += Frame.PAYLOAD_SIZE) {
            int doBajtu = Math.min(od + Frame.PAYLOAD_SIZE, plik.length);
            byte[] kawalek = Arrays.copyOfRange(plik, od, doBajtu);
            int seqNum = ramki.size() % 2;
            ramki.add(new Frame(Frame.DATA, seqNum, kawalek));
        }
        return ramki;
    }

    /*
      Lista ramek (w kolejności przyjęcia przez odbiorcę) -> plik.
      Skleja tylko dane użyteczne (bez dopełnienia).

      Sprawdza, czy numery idą na zmianę 0, 1, 0, 1, ... - inaczej rzuca wyjątek.
      Przy numeracji 0/1 wyłapie to powtórzoną ramkę (np. 0, 0) i pojedynczą brakującą
      (np. 0, [brak 1], 0), ale nie każdy błąd - np. brak dwóch kolejnych ramek
      jest niewidoczny. To ograniczenie numeracji 0/1, nie tej metody.
    */
    public static byte[] join(List<Frame> ramki) {
        if (ramki == null) {
            throw new IllegalArgumentException("Lista ramek nie może być null.");
        }
        ByteArrayOutputStream plik = new ByteArrayOutputStream();
        for (int i = 0; i < ramki.size(); i++) {
            Frame ramka = ramki.get(i);
            if (ramka.type != Frame.DATA) {
                throw new IllegalArgumentException("Ramka nr " + i + " nie jest ramką DATA.");
            }
            int oczekiwany = i % 2;
            if (ramka.seqNum != oczekiwany) {
                throw new IllegalArgumentException("Ramka nr " + i + " ma numer " + ramka.seqNum
                        + ", oczekiwano " + oczekiwany + " (zdublowana lub brakująca ramka).");
            }
            plik.writeBytes(ramka.getUsefulData());
        }
        return plik.toByteArray();
    }

    // Ile ramek powstanie z pliku o danej długości (ceil(dlugosc / 53))
    public static int frameCount(int dlugoscPliku) {
        return (dlugoscPliku + Frame.PAYLOAD_SIZE - 1) / Frame.PAYLOAD_SIZE;
    }
}
