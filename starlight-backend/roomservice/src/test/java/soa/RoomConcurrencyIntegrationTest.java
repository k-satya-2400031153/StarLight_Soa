package soa;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.ResponseEntity;
import soa.model.Room;
import soa.repo.RoomRepository;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public class RoomConcurrencyIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private RoomRepository roomRepository;

    @Test
    @DisplayName("[Concurrency] 20 parallel reservations on last 1 available room -> strictly 1x 201 and 19x 409 (zero overselling)")
    void twentyParallelRequestsOnLastRoomZeroOverselling() throws Exception {
        Room lastRoom = new Room(
                "Flash Sale Last Suite", "SUITE", "Goa",
                "Only one room available for concurrency test",
                30000, 2, "Pool,WiFi", "/images/room-suite.jpg",
                true, 1, 1, 4.9, 10
        );
        Room saved = roomRepository.saveAndFlush(lastRoom);
        Long roomId = saved.getId();

        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            Callable<Integer> task = () -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                ResponseEntity<String> resp = restTemplate.postForEntity(
                        "/api/rooms/" + roomId + "/reserve", null, String.class);
                return resp.getStatusCode().value();
            };
            futures.add(pool.submit(task));
        }

        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        start.countDown();

        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> f : futures) {
            statuses.add(f.get(15, TimeUnit.SECONDS));
        }
        pool.shutdownNow();

        long succeeded = statuses.stream().filter(s -> s == 201).count();
        long conflicts = statuses.stream().filter(s -> s == 409).count();

        assertThat(succeeded).as("Exactly one thread must win the last room").isEqualTo(1);
        assertThat(conflicts).as("All other 19 threads must fail cleanly with 409 Conflict").isEqualTo(19);

        Room finalRoom = roomRepository.findById(roomId).orElseThrow();
        assertThat(finalRoom.getRoomsLeft()).isEqualTo(0);
        assertThat(finalRoom.isAvailable()).isFalse();
        assertThat(finalRoom.getVersion()).isNotNull().isGreaterThanOrEqualTo(1L);
    }
}
