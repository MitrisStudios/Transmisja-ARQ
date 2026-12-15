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

  Numeracja: numer ramki = jej indeks MODULO podana wartość (0, 1, ..., modulo-1, 0, 1, ...).
    - modulo 2 (domyślne split/join): klasyczne Stop-and-Wait - na zmianę 0, 1, 0, 1, ...
      Odbiorca rozpoznaje po nim duplikat (ta sama ramka wysłana ponownie, bo zgubił się ACK).
    - modulo 8 (numery 3-bitowe, 0..7): Go-Back-N i Selective Repeat. Przy oknie w drodze
      jest kilka ramek naraz, więc numery muszą je rozróżniać. Rozmiar okna ograniczają
      same protokoły (GBN: okno <= modulo-1 = 7, SR: okno <= modulo/2 = 4).
    Pole numeru w ramce ma 2 B, więc modulo może wynosić od 2 do 65536.

  Przykład: plik 120 B, modulo 2 -> ramka seq 0: bajty 0-52 (53 B)
                                    ramka seq 1: bajty 53-105 (53 B)
                                    ramka seq 0: bajty 106-119 (14 B)
            ten sam plik, modulo 8 -> numery 0, 1, 2;  plik 10 ramek -> 0..7, 0, 1

  ROLA W PROJEKCIE:
    split()       - używają go protokoły na samym początku transmit(): plik -> kolejka ramek
                    do wysłania (StopAndWait z modulo 2, GoBackN/SelectiveRepeat z modulo 8),
    join()        - odwrotność split(); protokoły składają plik na bieżąco (dopisują dane każdej
                    przyjętej ramki), więc join() służy do składania z gotowej listy ramek
                    i do sprawdzania kolejności numerów,
    frameCount()  - liczba ramek bez tworzenia ich; używa StopAndWaitExperiment do wzoru teoretycznego.
*/
public final class FileSplitter {

    private FileSplitter() {} // tylko metody statyczne

    // Najmniejsze i największe dopuszczalne modulo (pole numeru w ramce ma 2 B)
    public static final int MIN_MODULO = 2;
    public static final int MAX_MODULO = 1 << 16;   // 65536

    // Plik -> lista ramek DATA z numerami 0, 1, 0, 1, ... (Stop-and-Wait)
    public static List<Frame> split(byte[] plik) {
        return split(plik, 2);
    }

    // Plik -> lista ramek DATA z numerami 0, 1, ..., modulo-1, 0, 1, ...
    public static List<Frame> split(byte[] plik, int modulo) {
        if (plik == null) {
            throw new IllegalArgumentException("Plik nie może być null.");
        }
        sprawdzModulo(modulo);
        List<Frame> ramki = new ArrayList<>();
        for (int od = 0; od < plik.length; od += Frame.PAYLOAD_SIZE) {
            int doBajtu = Math.min(od + Frame.PAYLOAD_SIZE, plik.length);
            byte[] kawalek = Arrays.copyOfRange(plik, od, doBajtu);
            int seqNum = ramki.size() % modulo;
            ramki.add(new Frame(Frame.DATA, seqNum, kawalek));
        }
        return ramki;
    }

    // Lista ramek z numerami 0, 1, 0, 1, ... -> plik (Stop-and-Wait)
    public static byte[] join(List<Frame> ramki) {
        return join(ramki, 2);
    }

    /*
      Lista ramek (w kolejności przyjęcia przez odbiorcę) -> plik.
      Skleja tylko dane użyteczne (bez dopełnienia).

      Sprawdza, czy numery idą po kolei modulo (0, 1, ..., modulo-1, 0, ...) - inaczej rzuca wyjątek.
      Wyłapie powtórzoną ramkę i brakującą ramkę, ale nie brak dokładnie 'modulo' kolejnych
      ramek (numeracja się "zawija" i znowu pasuje) - np. przy modulo 2 brak dwóch kolejnych
      ramek jest niewidoczny. To ograniczenie skończonej numeracji, nie tej metody.
    */
    public static byte[] join(List<Frame> ramki, int modulo) {
        if (ramki == null) {
            throw new IllegalArgumentException("Lista ramek nie może być null.");
        }
        sprawdzModulo(modulo);
        ByteArrayOutputStream plik = new ByteArrayOutputStream();
        for (int i = 0; i < ramki.size(); i++) {
            Frame ramka = ramki.get(i);
            if (ramka.type != Frame.DATA) {
                throw new IllegalArgumentException("Ramka nr " + i + " nie jest ramką DATA.");
            }
            int oczekiwany = i % modulo;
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

    private static void sprawdzModulo(int modulo) {
        if (modulo < MIN_MODULO || modulo > MAX_MODULO) {
            throw new IllegalArgumentException("Modulo numeracji musi być w zakresie "
                    + MIN_MODULO + ".." + MAX_MODULO + " (pole numeru ma 2 B), podano: " + modulo);
        }
    }
}
