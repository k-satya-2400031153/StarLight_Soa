package soa.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class GatewayServiceLoadBalancerTest {

    @Test
    @DisplayName("[Positive] GatewayService resolves URI through LoadBalancerClient when available")
    void usesLoadBalancerClient() {
        DiscoveryClient dc = mock(DiscoveryClient.class);
        LoadBalancerClient lb = mock(LoadBalancerClient.class);
        when(lb.choose("ROOM-SERVICE")).thenReturn(
                new DefaultServiceInstance("room-2", "ROOM-SERVICE", "10.0.0.12", 8082, false)
        );

        GatewayService gs = new GatewayService(dc, lb);
        String resolved = gs.getServiceUrl("ROOM-SERVICE");

        assertThat(resolved).isEqualTo("http://10.0.0.12:8082");
        assertThat(URI.create(resolved).getPort()).isEqualTo(8082);
    }
}
