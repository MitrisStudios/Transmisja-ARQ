package frame;

import java.util.Arrays;
import Detection.ErrorDetector;

/*
  Ramka transmisyjna: Block-Aligned Hybrid z wirtualnym dopełnieniem.

  Co leci przez kanał (tylko dane użyteczne, bez dopełnienia):
    | TYP 1 B | NR SEKW. 2 B | DŁUGOŚĆ 1 B | DANE: DŁUGOŚĆ bajtów | SUMA KONTROLNA |

  Z czego liczona jest suma kontrolna (ciało ramki, zawsze 57 B):
    | nagłówek 4 B | DANE dopełnione zerami do 53 B |

  Dopełnienia nie wysyłamy - nadawca i odbiorca dopisują zera u siebie
  w ten sam sposób (getBody). Dzięki temu ciało zawsze ma 57 B = 8 bloków
  po 57 bitów dla kodu Hamminga (63,57), a kanałem leci tylko to, co potrzebne.
  Dotyczy to też ramek ACK/NACK (DŁUGOŚĆ = 0).

  ROLA W PROJEKCIE - ramka to "koperta", w której wszystko podróżuje przez kanał:
    - FileSplitter    tnie plik na ramki DATA (konstruktor),
    - ArqSystem       nadawca: toBytes() -> kanał; odbiorca: check()/fromBytes(),
                      odbiorca tworzy też ramki ACK/NACK i odsyła je tą samą drogą,
    - Main, BscExperiment  testują pojedynczą ramkę.
  Kod detekcyjny (ErrorDetector) jest podawany z zewnątrz - ramka nie wie, czy to
  parzystość, czy CRC; pyta go tylko o rozmiar sumy (getChecksumBits) i o samą sumę.
  Dzięki temu nowy kod (CRC-16, Hamming) nie wymaga żadnych zmian w tej klasie.

  Mapa metod:
    konstruktor        - ramka w pamięci (dane dopełnione zerami do 53 B)
    getBody()          - 57-bajtowe ciało, z którego liczona jest suma
    toBytes()          - NADAWCA: ramka -> bajty do kanału (bez dopełnienia)
    fromBytes()        - ODBIORCA: bajty z kanału -> ramka albo null (błąd)
    check()            - ODBIORCA: to samo sprawdzenie, ale zwraca powód odrzucenia
    decode()           - wspólna logika fromBytes/check (kolejność sprawdzania)
    getUsefulData()    - same dane pliku, bez zer dopełnienia
*/
public class Frame {
    public static final byte DATA = 0;
    public static final byte ACK  = 1;
    public static final byte NACK = 2;
    public static final int HEADER_SIZE = 4; // typ (1 B) + numer sekwencyjny (2 B) + długość użyteczna (1 B)

    // Ciało ramki = 4 B nagłówka + 53 B danych = 57 B = 456 bitów
    // = dokładnie 8 bloków po 57 bitów dla cyklicznego kodu Hamminga (63,57).
    public static final int PAYLOAD_SIZE = 53;
    public static final int BODY_SIZE = HEADER_SIZE + PAYLOAD_SIZE;

    /*
      Wynik sprawdzenia odebranej ramki. Rozróżniamy, KTO wykrył błąd:
        OK             - suma kontrolna się zgadza i pola mają sens
        CHECKSUM_FAIL  - błąd wykrył KOD DETEKCYJNY (suma się nie zgadza)
        INVALID_HEADER - suma się zgodziła (kod PRZEPUŚCIŁ błąd), ale pola
                         nagłówka nie mają sensu - błąd złapała dopiero kontrola ramki
      Dzięki temu w eksperymentach można osobno mierzyć skuteczność samego kodu
      i skuteczność całego odbiornika.
    */
    public enum Status { OK, CHECKSUM_FAIL, INVALID_HEADER }

    // Pola ramki (odpowiadają polom nagłówka + danym + sumie)
    public byte type;        // DATA / ACK / NACK
    public int seqNum;       // numer sekwencyjny: w Stop-and-Wait 0 albo 1; w ACK/NACK - której ramki dotyczy
    public int dataLen;      // ile bajtów danych jest UŻYTECZNYCH (0-53); reszta payload to zera
    public byte[] payload;   // dla DATA zawsze PAYLOAD_SIZE bajtów (dane + zera), dla ACK/NACK pusta
    public byte[] checksum;  // suma kontrolna; wypełniana przez toBytes() albo przy odbiorze

    public Frame(byte type, int seqNum, byte[] rawData) {
        this.type = type;
        this.seqNum = seqNum;
        this.checksum = new byte[0];

        if (rawData != null && rawData.length > PAYLOAD_SIZE) {
            // Bez tego dane byłyby po cichu obcięte, a ramka i tak przeszłaby weryfikację
            throw new IllegalArgumentException(
                    "Za dużo danych w ramce: " + rawData.length + " B (maks. " + PAYLOAD_SIZE + " B)");
        }

        if (type == DATA && rawData != null) {
            this.dataLen = rawData.length;
            this.payload = Arrays.copyOf(rawData, PAYLOAD_SIZE); // dopełnia zerami (tylko w pamięci, nie w kanale)
        } else {
            this.dataLen = 0;
            this.payload = new byte[0];
        }
    }

    // Ciało ramki chronione sumą kontrolną: nagłówek + dane dopełnione zerami.
    // Zawsze BODY_SIZE (57) bajtów - także dla ACK/NACK.
    public byte[] getBody() {
        byte[] body = new byte[BODY_SIZE]; // nowa tablica jest wypełniona zerami = dopełnienie
        body[0] = type;
        body[1] = (byte) (seqNum >> 8);
        body[2] = (byte) seqNum;
        body[3] = (byte) dataLen;
        System.arraycopy(payload, 0, body, HEADER_SIZE, dataLen);
        return body;
    }

    // Zamiana ramki na bajty do wysłania w kanał.
    // Suma liczona z pełnego (dopełnionego) ciała, ale wysyłamy tylko nagłówek + dataLen bajtów danych.
    public byte[] toBytes(ErrorDetector detector) {
        byte[] body = getBody();
        int checksumLen = checksumBytes(detector);
        this.checksum = longToBytes(detector.calculate(body), checksumLen);

        int sentLen = HEADER_SIZE + dataLen;                       // bez dopełnienia
        byte[] full = Arrays.copyOf(body, sentLen + checksumLen);  // nagłówek + dane + miejsce na sumę
        System.arraycopy(checksum, 0, full, sentLen, checksumLen);
        return full;
    }

    // Odtworzenie ramki z bajtów odebranych z kanału.
    // Zwraca null, jeśli wykryto błąd (kodem albo kontrolą nagłówka).
    public static Frame fromBytes(byte[] bytes, ErrorDetector detector) {
        Decoded d = decode(bytes, detector);
        return d.status == Status.OK ? d.frame : null;
    }

    // To samo sprawdzenie co fromBytes, ale zwraca POWÓD odrzucenia (do statystyk).
    public static Status check(byte[] bytes, ErrorDetector detector) {
        return decode(bytes, detector).status;
    }

    private record Decoded(Status status, Frame frame) {}

    // Kolejność jest ważna: najpierw suma kontrolna, dopiero potem odczyt pól.
    // Dopóki suma nie jest sprawdzona, żadne pole (typ, długość) nie jest wiarygodne.
    private static Decoded decode(byte[] bytes, ErrorDetector detector) {
        int checksumLen = checksumBytes(detector);

        // 0. Kontrola struktury na podstawie DŁUGOŚCI TABLICY (nie nagłówka).
        //    Kanał nie zmienia długości tablicy, więc to łapie tylko błędy programisty.
        if (bytes == null || bytes.length < HEADER_SIZE + checksumLen) {
            return new Decoded(Status.INVALID_HEADER, null);
        }
        int receivedDataLen = bytes.length - HEADER_SIZE - checksumLen; // ile bajtów danych faktycznie przyszło
        if (receivedDataLen > PAYLOAD_SIZE) {
            return new Decoded(Status.INVALID_HEADER, null);
        }

        // 1. Odbudowa ciała: nagłówek + odebrane dane + zera dopisane przez odbiorcę (wirtualne dopełnienie)
        int sentLen = HEADER_SIZE + receivedDataLen;
        byte[] body = new byte[BODY_SIZE];
        System.arraycopy(bytes, 0, body, 0, sentLen);
        byte[] receivedChecksum = Arrays.copyOfRange(bytes, sentLen, bytes.length);

        // 2. Weryfikacja sumy kontrolnej - tu działa KOD DETEKCYJNY
        if (!detector.verify(body, bytesToLong(receivedChecksum))) {
            return new Decoded(Status.CHECKSUM_FAIL, null);
        }

        // 3. Suma się zgadza - sprawdzamy, czy pola mają sens.
        //    Jeśli nie, to kod przepuścił błąd, a złapała go dopiero ta kontrola.
        byte type = body[0];
        if (type != DATA && type != ACK && type != NACK) {
            return new Decoded(Status.INVALID_HEADER, null);
        }
        int dataLen = body[3] & 0xFF;
        if (dataLen != receivedDataLen) {
            // pole DŁUGOŚĆ nie zgadza się z liczbą faktycznie odebranych bajtów danych
            return new Decoded(Status.INVALID_HEADER, null);
        }
        if (type != DATA && dataLen != 0) {
            // ACK/NACK nie niosą danych
            return new Decoded(Status.INVALID_HEADER, null);
        }

        // 4. Budowa obiektu ramki
        int seqNum = ((body[1] & 0xFF) << 8) | (body[2] & 0xFF);
        Frame frame = new Frame(type, seqNum, null);
        frame.dataLen = dataLen;
        frame.payload = (type == DATA) ? Arrays.copyOfRange(body, HEADER_SIZE, BODY_SIZE) : new byte[0];
        frame.checksum = receivedChecksum;
        return new Decoded(Status.OK, frame);
    }

    // Ile pełnych bajtów zajmuje suma kontrolna (parzystość 1 bit -> 1 B, Hamming 48 bitów -> 6 B)
    private static int checksumBytes(ErrorDetector detector) {
        return (detector.getChecksumBits() + 7) / 8;
    }

    // long -> n bajtów, najstarszy bajt pierwszy (big-endian)
    private static byte[] longToBytes(long value, int n) {
        byte[] result = new byte[n];
        for (int i = n - 1; i >= 0; i--) {
            result[i] = (byte) value;
            value >>>= 8;
        }
        return result;
    }

    // n bajtów -> long, odwrotność longToBytes
    private static long bytesToLong(byte[] bytes) {
        long value = 0;
        for (byte b : bytes) {
            value = (value << 8) | (b & 0xFF);
        }
        return value;
    }

    // Zwraca właściwe bajty pliku (odcina zera dopisane na końcu)
    public byte[] getUsefulData() {
        return Arrays.copyOf(payload, Math.min(dataLen, payload.length));
    }
}
