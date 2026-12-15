package channel;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/*
  Kanał "ze scenariuszem": psuje wskazane bity tylko przy wybranych przesłaniach.

    new ScriptedChannel().psuj(2, 23)   = przy DRUGIM wywołaniu transmit() odwróć bit 23,
    .psuj(1, 6, 7).psuj(4, 100)         = przy 1. przesłaniu bity 6 i 7, przy 4. bit 100.
  Pozostałe przesłania przechodzą bez zmian. Przesłania numerujemy od 1.

  Różnica względem ManualErrorChannel: tamten psuje te same bity przy KAŻDYM przesłaniu,
  ten - tylko w wybranych momentach. Dzięki temu da się zaplanować przebieg protokołu,
  np. "zepsuj trzecią wysłaną ramkę DATA" albo "zepsuj drugi ACK".

  ROLA W PROJEKCIE:
    - app.StopAndWaitDemo  - scenariusze z błędem w konkretnym momencie,
    - testy protokołów (Go-Back-N, Selective Repeat) - wynik zawsze ten sam,
      w przeciwieństwie do losowego BSC.
  Licznik przesłań (getTransmissionCount) pozwala w testach sprawdzić,
  ile razy protokół użył kanału, np. ile ramek DATA wysłał.
*/
public class ScriptedChannel implements Channel {
    private final Map<Integer, int[]> bledy = new HashMap<>();   // nr przesłania -> bity do odwrócenia
    private int licznik = 0;                                    // ile razy wywołano transmit()
    private boolean verbose = false;                            // wypisywanie, kiedy kanał coś psuje

    // Zaplanuj błąd: przy przesłaniu nr 'ktorePrzeslanie' (od 1) odwróć podane bity.
    // Zwraca this, żeby można było łączyć wywołania: .psuj(1, 5).psuj(3, 40)
    public ScriptedChannel psuj(int ktorePrzeslanie, int... bity) {
        if (ktorePrzeslanie < 1) {
            throw new IllegalArgumentException("Przesłania numerujemy od 1, podano: " + ktorePrzeslanie);
        }
        bledy.put(ktorePrzeslanie, bity.clone());
        return this;
    }

    // Włącza wypisywanie "[kanał odwraca bity ...]" przy każdym zaplanowanym błędzie (do demo)
    public ScriptedChannel verbose(boolean wlacz) {
        this.verbose = wlacz;
        return this;
    }

    @Override
    public byte[] transmit(byte[] data) {
        if (data == null) {
            throw new IllegalArgumentException("Przesyłana tablica bajtów nie może być null.");
        }
        licznik++;
        byte[] wynik = data.clone();               // oryginał nadawcy zostaje nietknięty
        int[] bity = bledy.get(licznik);
        if (bity == null) {
            return wynik;                          // to przesłanie bez błędów
        }

        int wszystkieBity = wynik.length * 8;
        for (int bit : bity) {
            if (bit < 0 || bit >= wszystkieBity) {
                throw new IllegalArgumentException("Przesłanie " + licznik + ": bit " + bit
                        + " poza ramką (dozwolone 0.." + (wszystkieBity - 1) + ").");
            }
            Channel.flipBit(wynik, bit);
        }
        if (verbose) {
            System.out.println("      [kanał odwraca bity " + Arrays.toString(bity) + "]");
        }
        return wynik;
    }

    // Ile razy wywołano transmit() (przydatne w testach protokołów)
    public int getTransmissionCount() {
        return licznik;
    }
}
