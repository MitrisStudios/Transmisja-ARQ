package app;

/*
  Wspólne kawałki legend wypisywanych przed wynikami każdego programu z pakietu app:
    wypiszPolaWynikow()      - pola podsumowania przebiegu w demach
                               (StopAndWaitDemo, SlidingWindowDemo),
    wypiszKolumnyProtokolow() - kolumny tabel wspólne dla eksperymentów z całym plikiem
                               (StopAndWaitExperiment, ProtocolExperiment).
  Rzeczy specyficzne (log protokołu, kolumny tylko jednego programu) każdy program
  dopisuje sam w swojej metodzie wypiszLegende(), używając pole()/podpole().
*/
final class Legenda {

    private Legenda() {}

    static void wypiszNaglowek(String tytul) {
        System.out.println();
        System.out.println("=".repeat(100));
        System.out.println(tytul);
        System.out.println("=".repeat(100));
    }

    // Pola z podsumowania każdego przebiegu
    static void wypiszPolaWynikow() {
        wypiszNaglowek("LEGENDA - pola podsumowania pod każdym przebiegiem");
        pole("Plik poprawny",     "czy odbiorca złożył DOKŁADNIE ten plik, który był wysłany (TAK / NIE)");
        pole("wysłane DATA",      "ile razy nadawca wysłał ramkę z danymi - razem z powtórkami");
        pole("retransmisje",      "ile z tych wysłań to powtórki ramek wysłanych już wcześniej");
        pole("wykryte",           "ramki DATA odrzucone przez odbiorcę, bo kod detekcyjny (albo kontrola");
        pole("",                  "nagłówka) wykrył przekłamanie");
        pole("niewykryte",        "ramki DATA przyjęte mimo przekłamania - kod nie zauważył błędu,");
        pole("",                  "do pliku trafiły złe dane");
        pole("zepsute ACK/NACK",  "potwierdzenia, które nadawca odrzucił, bo doszły uszkodzone");
        pole("zgubione",          "ramki, które nadawca uznał za dostarczone, a odbiorca ich nie przyjął");
        pole("",                  "(tylko przy niewykrytym błędzie w potwierdzeniu)");
        pole("Czas",              "czas całej transmisji w czasach bitu (1 = czas wysłania jednego bitu):");
        pole("",                  "od pierwszego bitu do odebrania ostatniego potwierdzenia");
        pole("D",                 "opóźnienie propagacji - czas przelotu sygnału w jedną stronę");
        pole("przepustowość",     "bity danych pliku / czas (0..1) - ile łącza zajęły UŻYTECZNE dane;");
        pole("",                  "uwzględnia czekanie na ACK, więc rozróżnia protokoły");
        pole("efektywność",       "bity danych pliku / wszystkie wysłane bity (0..1) - ile bitów się");
        pole("",                  "\"opłaciło\" (bez nagłówków, sum kontrolnych, ACK-ów i powtórek); nie zależy od czasu");
    }

    // Kolumny tabel eksperymentów, w których protokół przesyła cały plik wiele razy (przebiegi)
    static void wypiszKolumnyProtokolow(int ramekWPliku, int przebiegi) {
        pole("Próby/ramkę",   "średnio ile razy wysłano jedną ramkę DATA = wysłane DATA / " + ramekWPliku + " ramek");
        pole("",              "(1.000 = bez retransmisji); \"-\" gdy któryś przebieg nie doszedł do końca");
        pole("Efektywność",   "bity danych pliku / wszystkie wysłane bity (0..1) - ile bitów się");
        pole("",              "\"opłaciło\" (bez nagłówków, sum kontrolnych, ACK-ów i powtórek)");
        pole("Przepustowość", "bity danych pliku / czas transmisji (0..1) - uwzględnia też czekanie");
        pole("",              "na ACK, więc to ona pokazuje różnicę między protokołami");
        pole("Niewykryte",    "średnio na jeden plik: ramki DATA przyjęte mimo przekłamania");
        pole("",              "(kod detekcyjny nie zauważył błędu - do pliku trafiły złe dane)");
        pole("Zgubione",      "średnio na jeden plik: ramki uznane przez nadawcę za dostarczone,");
        pole("",              "których odbiorca nie przyjął (niewykryty błąd w ACK)");
        pole("Pliki OK",      "w ilu z " + przebiegi + " przebiegów odbiorca złożył plik identyczny z wysłanym");
        pole("Ukończone",     "w ilu z " + przebiegi + " przebiegów transmisja doszła do końca pliku");
        pole("",              "(nie przekroczono limitu " + arq.ArqProtocol.DEFAULT_MAX_ATTEMPTS + " prób jednej ramki)");
    }

    // Jedna linia legendy: nazwa pola wyrównana do lewej, opis obok
    static void pole(String nazwa, String opis) {
        System.out.printf("  %-21s %s%n", nazwa, opis);
    }

    // Podpunkt pod polem (np. możliwe reakcje odbiorcy): wyrównany w drugiej kolumnie
    static void podpole(String nazwa, String opis) {
        System.out.printf("  %-21s   %-34s %s%n", "", nazwa, opis);
    }
}
