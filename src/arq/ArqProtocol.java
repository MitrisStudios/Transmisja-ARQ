package arq;

import channel.Channel;

import Detection.ErrorDetector;

/*
  Wspólny interfejs wszystkich protokołów ARQ: Stop-and-Wait, Go-Back-N, Selective Repeat.

  Po co: eksperymenty porównują protokoły w jednej pętli. Każdy protokół ma te same metody,
  więc eksperyment nie musi wiedzieć, z którym akurat pracuje (tak jak Channel dla kanałów
  i ErrorDetector dla kodów).

  Jeden obiekt protokołu = jedna transmisja na JEDNEJ parze kanałów. Kanał może mieć pamięć
  (Gilbert-Elliott pamięta stan, BSC - stan generatora), więc w każdym przebiegu eksperymentu
  tworzymy nowe kanały i nowy protokół. Służy do tego Factory - "przepis na protokół":
    ArqProtocol.Factory f = StopAndWait::new;
    ArqProtocol p = f.create(new BscChannel(p, 1), new BscChannel(p, 2), new Crc8Detector());

  MODEL CZASU (wspólny dla wszystkich protokołów):
    - jednostka: czas bitu - wysłanie ramki n-bitowej trwa n,
    - opóźnienie propagacji D w każdą stronę (DEFAULT_PROPAGATION_DELAY),
    - łącze dwukierunkowe: ACK/NACK idą kanałem zwrotnym równolegle z danymi,
    - nadawca dowiaduje się o porażce w chwili, w której doszłaby odpowiedź
      (timeout = czas oczekiwania na ACK, bez dodatkowego zapasu).
  Wynik: SimulationStats.elapsedTime i throughput().

  Implementacje: StopAndWait (numery 0/1), GoBackN i SelectiveRepeat (numery 0..7) - etap 3.
*/
public interface ArqProtocol {

    // Opóźnienie propagacji w jedną stronę, w czasach bitu (ok. dwie ramki DATA)
    long DEFAULT_PROPAGATION_DELAY = 1000;

    // Limit prób jednej ramki - przy bardzo dużym p symulacja kończy się zamiast trwać w nieskończoność
    int DEFAULT_MAX_ATTEMPTS = 1000;

    // Nazwa do wyników, np. "Stop-and-Wait", "Go-Back-N", "Selective Repeat"
    String getName();

    // Przesyła cały plik i zwraca statystyki tej transmisji
    SimulationStats transmit(byte[] file);

    // Czy odbiorca złożył dokładnie wysłany plik (po transmit)
    boolean isFileCorrect(byte[] original);

    // false = transmisję przerwano, bo któraś ramka przekroczyła limit prób
    boolean isCompleted();

    // Przepis na protokół: jak go utworzyć na podanych (nowych) kanałach
    @FunctionalInterface
    interface Factory {
        ArqProtocol create(Channel forward, Channel backward, ErrorDetector detector);
    }
}
