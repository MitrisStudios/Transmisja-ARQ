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
     * Efektywność transmisji: stosunek bitów użytecznych do wszystkich przesłanych bitów.
     */
    public double efficiency() {
        return totalBits == 0 ? 0.0 : usefulBits / (double) totalBits;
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
        System.out.println("============================");
    }

    /**
     * Zwraca nagłówek pliku CSV zgodny z kolejnością pól w toCsvRow().
     */
    public static String csvHeader() {
        return "detector,p,protocol,totalBits,usefulBits,framesSent,retransmissions,"
                + "detectedErrors,undetectedErrors,ackBits,corruptedAcks,lostFrames,"
                + "efficiency,undetectedRate";
    }

    /**
     * Zwraca pojedynczy wiersz CSV z wartościami statystyk (kropka jako separator dziesiętny).
     */
    public String toCsvRow() {
        return String.format(Locale.US,
                "%s,%s,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.6f,%.6f",
                detector, p, protocol,
                totalBits, usefulBits, framesSent, retransmissions,
                detectedErrors, undetectedErrors, ackBits, corruptedAcks, lostFrames,
                efficiency(), undetectedRate());
    }
}