package arq;

import java.util.Locale;

/**
 * Zbiorcze statystyki pojedynczego przebiegu symulacji (zadanie B3).
 * Wykorzystywane w eksperymencie BSC oraz w protokołach ARQ.
 */
public class SimulationStats {
    // Opcjonalne pola konfiguracji (z wartościami domyślnymi)
    public String detector = "nieznany";
    public double p = 0.0;
    public String protocol = "brak";

    // Uzgodnione pola zliczające (sekcja 6.2)
    public long totalBits;
    public long usefulBits;
    public int framesSent;
    public int retransmissions;
    public int detectedErrors;
    public int undetectedErrors;
    public long ackBits;
    public int corruptedAcks;
    public int lostFrames;

    /**
     * Model czasu (etap 3, dopisane w kroku 0 przez osobę A).
     * Czas całej transmisji w "czasach bitu": od pierwszego wysłanego bitu do odebrania
     * ostatniego potwierdzenia przez nadawcę. Wysłanie ramki n-bitowej trwa n,
     * przelot sygnału w jedną stronę trwa tyle, ile opóźnienie propagacji protokołu.
     * 0 = przebieg bez modelu czasu (np. eksperyment BSC na jednej ramce).
     */
    public long elapsedTime;

    /**
     * Efektywność transmisji: stosunek bitów użytecznych do wszystkich przesłanych bitów.
     */
    public double efficiency() {
        return totalBits == 0 ? 0.0 : usefulBits / (double) totalBits;
    }

    /**
     * Przepustowość: bity użyteczne na jednostkę czasu (czas bitu), od 0 do 1.
     * W odróżnieniu od efficiency() uwzględnia czas, w którym łącze stoi bezczynnie
     * (np. nadawca Stop-and-Wait czeka na ACK) - to pokazuje przewagę protokołów z oknem.
     */
    public double throughput() {
        return elapsedTime == 0 ? 0.0 : usefulBits / (double) elapsedTime;
    }

    /**
     * Odsetek ramek DATA przyjętych mimo przekłamania (błędy niewykryte / wysłane ramki).
     */
    public double undetectedRate() {
        return framesSent == 0 ? 0.0 : undetectedErrors / (double) framesSent;
    }

    /**
     * Czytelne wypisanie wszystkich pól i wskaźników w konsoli.
     */
    public void print() {
        int okFrames = framesSent - detectedErrors - undetectedErrors;
        System.out.println("=== STATYSTYKI SYMULACJI ===");
        System.out.printf(Locale.US, "Konfiguracja:       detektor=%s, p=%s, protokół=%s%n", detector, p, protocol);
        System.out.println("Wysłane ramki DATA: " + framesSent + " (retransmisje: " + retransmissions + ")");
        System.out.println("Ramki bez błędu:    " + okFrames);
        System.out.println("Błędy wykryte:      " + detectedErrors);
        System.out.println("Błędy niewykryte:   " + undetectedErrors);
        System.out.println("Bity łącznie:       " + totalBits + " (użyteczne: " + usefulBits + ", ACK: " + ackBits + ")");
        System.out.println("Uszkodzone ACK:     " + corruptedAcks + " | Utracone ramki: " + lostFrames);
        System.out.printf(Locale.US, "Efektywność:        %.6f%n", efficiency());
        System.out.printf(Locale.US, "Odsetek niewykr.:   %.6f%n", undetectedRate());
        System.out.printf(Locale.US, "Czas transmisji:    %d (przepustowość: %.6f)%n", elapsedTime, throughput());
        System.out.println("============================");
    }

    /**
     * Zwraca nagłówek pliku CSV zgodny z kolejnością pól w toCsvRow().
     */
    public static String csvHeader() {
        return "detector,p,protocol,totalBits,usefulBits,framesSent,retransmissions,"
                + "detectedErrors,undetectedErrors,ackBits,corruptedAcks,lostFrames,"
                + "efficiency,undetectedRate,elapsedTime,throughput";
    }

    /**
     * Zwraca pojedynczy wiersz CSV z wartościami statystyk (kropka jako separator dziesiętny).
     */
    public String toCsvRow() {
        return String.format(Locale.US,
                "%s,%s,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.6f,%.6f,%d,%.6f",
                detector, p, protocol,
                totalBits, usefulBits, framesSent, retransmissions,
                detectedErrors, undetectedErrors, ackBits, corruptedAcks, lostFrames,
                efficiency(), undetectedRate(), elapsedTime, throughput());
    }
}