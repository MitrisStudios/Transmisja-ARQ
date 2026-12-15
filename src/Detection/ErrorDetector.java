package Detection;

/*
  Wspólny interfejs dla wszystkich kodów detekcyjnych (parzystość, CRC8/32, Hamming).
  Nadawca liczy sumę kontrolną przez calculate() i dopisuje ją do ramki,
  odbiorca sprawdza ją przez verify().

  Gdzie jest używany: frame.Frame.toBytes() woła calculate() (nadawca),
  frame.Frame.decode() woła verify() (odbiorca). Reszta programu tylko przekazuje
  wybrany kod dalej (protokoły ARQ, eksperymenty) i czyta getName() do wyników.

  Nowy kod (np. CRC-16, Hamming) = nowa klasa implementująca ten interfejs.
  Ramka, kanały i protokół działają z nim bez zmian. Suma zwracana jest jako long,
  więc mieści się do 64 bitów (Hamming dla 57 B ramki: 48 bitów).
 */
public interface ErrorDetector {

    /** Nazwa kodu, np. do wypisywania wyników. */
    String getName();

    /** Ile bitów zajmuje suma kontrolna (parzystość: 1, CRC8: 8, ...). */
    int getChecksumBits();

    /** Liczy sumę kontrolną dla danych. */
    long calculate(byte[] data);

    /** Zwraca true, jeśli suma kontrolna pasuje do danych (nie wykryto błędu). */
    default boolean verify(byte[] data, long checksum) {
        return calculate(data) == checksum;
    }
}
