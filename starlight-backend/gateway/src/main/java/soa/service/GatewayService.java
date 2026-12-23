package soa.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import jakarta.servlet.http.HttpServletRequest;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class GatewayService {

    private final DiscoveryClient DC;

    @Autowired(required = false)
    private LoadBalancerClient loadBalancerClient;

    @Value("${starlight.ml.url:http://ml-service:8084}")
    private String mlServiceFallbackUrl = "http://ml-service:8084";

    @Autowired
    public GatewayService(DiscoveryClient DC) {
        this.DC = DC;
    }

    public GatewayService(DiscoveryClient DC, LoadBalancerClient loadBalancerClient) {
        this.DC = DC;
        this.loadBalancerClient = loadBalancerClient;
    }

    public String getServiceUrl(String serviceName) {
        if (loadBalancerClient != null) {
            ServiceInstance chosen = loadBalancerClient.choose(serviceName);
            if (chosen != null) {
                return chosen.getUri().toString();
            }
        }
        List<ServiceInstance> instances = DC.getInstances(serviceName);
        if (instances.isEmpty()) {
            if ("ML-SERVICE".equalsIgnoreCase(serviceName) && mlServiceFallbackUrl != null && !mlServiceFallbackUrl.isBlank()) {
                return mlServiceFallbackUrl;
            }
            return null;
        }
        return instances.get(0).getUri().toString();
    }

    // GET request forwarding
    public ResponseEntity<String> invokeGet(String serviceName, String endpoint) {
        String baseUrl = getServiceUrl(serviceName);
        if (baseUrl == null) {
            return serviceUnavailable(serviceName, null);
        }
        String url = baseUrl + "/" + endpoint;
        System.out.println("Gateway → GET " + url);

        try {
            RestClient client = RestClient.create();
            var req = client.get().uri(url);
            propagateHeaders(req);
            String response = req
                    .retrieve()
                    .body(String.class);
            return ResponseEntity.ok(response);
        } catch (HttpClientErrorException e) {
            return ResponseEntity.status(e.getStatusCode()).body(e.getResponseBodyAsString());
        } catch (HttpServerErrorException e) {
            return ResponseEntity.status(e.getStatusCode()).body(e.getResponseBodyAsString());
        } catch (ResourceAccessException e) {
            return serviceUnavailable(serviceName, baseUrl);
        } catch (Exception e) {
            return internalError(e);
        }
    }

    // POST request forwarding
    public ResponseEntity<String> invokePost(String serviceName, String endpoint, Object data) {
        String baseUrl = getServiceUrl(serviceName);
        if (baseUrl == null) {
            return serviceUnavailable(serviceName, null);
        }
        String url = baseUrl + "/" + endpoint;
        System.out.println("Gateway → POST " + url);

        try {
            RestClient client = RestClient.create();
            var req = client.post()
                    .uri(url)
                    .header("Content-Type", "application/json");
            propagateHeaders(req);
            String response = req
                    .body(data)
                    .retrieve()
                    .body(String.class);
            return ResponseEntity.status(201).body(response);
        } catch (HttpClientErrorException e) {
            return ResponseEntity.status(e.getStatusCode()).body(e.getResponseBodyAsString());
        } catch (HttpServerErrorException e) {
            return ResponseEntity.status(e.getStatusCode()).body(e.getResponseBodyAsString());
        } catch (ResourceAccessException e) {
            return serviceUnavailable(serviceName, baseUrl);
        } catch (Exception e) {
            return internalError(e);
        }
    }

    // PUT request forwarding
    public ResponseEntity<String> invokePut(String serviceName, String endpoint, Object data) {
        String baseUrl = getServiceUrl(serviceName);
        if (baseUrl == null) {
            return serviceUnavailable(serviceName, null);
        }
        String url = baseUrl + "/" + endpoint;
        System.out.println("Gateway → PUT " + url);

        try {
            RestClient client = RestClient.create();
            var req = client.put()
                    .uri(url)
                    .header("Content-Type", "application/json");
            propagateHeaders(req);
            String response = req
                    .body(data)
                    .retrieve()
                    .body(String.class);
            return ResponseEntity.ok(response);
        } catch (HttpClientErrorException e) {
            return ResponseEntity.status(e.getStatusCode()).body(e.getResponseBodyAsString());
        } catch (HttpServerErrorException e) {
            return ResponseEntity.status(e.getStatusCode()).body(e.getResponseBodyAsString());
        } catch (ResourceAccessException e) {
            return serviceUnavailable(serviceName, baseUrl);
        } catch (Exception e) {
            return internalError(e);
        }
    }

    // DELETE request forwarding
    public ResponseEntity<String> invokeDelete(String serviceName, String endpoint) {
        String baseUrl = getServiceUrl(serviceName);
        if (baseUrl == null) {
            return serviceUnavailable(serviceName, null);
        }
        String url = baseUrl + "/" + endpoint;
        System.out.println("Gateway → DELETE " + url);

        try {
            RestClient client = RestClient.create();
            var req = client.delete().uri(url);
            propagateHeaders(req);
            String response = req
                    .retrieve()
                    .body(String.class);
            return ResponseEntity.ok(response);
        } catch (HttpClientErrorException e) {
            return ResponseEntity.status(e.getStatusCode()).body(e.getResponseBodyAsString());
        } catch (HttpServerErrorException e) {
            return ResponseEntity.status(e.getStatusCode()).body(e.getResponseBodyAsString());
        } catch (ResourceAccessException e) {
            return serviceUnavailable(serviceName, baseUrl);
        } catch (Exception e) {
            return internalError(e);
        }
    }

    private void propagateHeaders(RestClient.RequestHeadersSpec<?> req) {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            HttpServletRequest incoming = attrs.getRequest();
            String idem = incoming.getHeader("Idempotency-Key");
            if (idem != null && !idem.isBlank()) {
                req.header("Idempotency-Key", idem);
            }
            String corrId = incoming.getHeader("X-Correlation-ID");
            if (corrId == null || corrId.isBlank()) {
                Object attr = incoming.getAttribute("correlationId");
                if (attr != null) corrId = attr.toString();
            }
            if (corrId != null && !corrId.isBlank()) {
                req.header("X-Correlation-ID", corrId);
            }
        }
    }

    private ResponseEntity<String> serviceUnavailable(String serviceName, String baseUrl) {
        String msg = baseUrl == null
                ? "Service not registered with Eureka: " + serviceName
                : "Cannot connect to " + serviceName + " at " + baseUrl;
        return ResponseEntity.status(503)
                .body("{\"status\":\"error\",\"error\":\"Service Unavailable\",\"message\":\"" + msg + "\"}");
    }

    private ResponseEntity<String> internalError(Exception e) {
        return ResponseEntity.status(500)
                .body("{\"status\":\"error\",\"error\":\"Internal Gateway Error\",\"message\":\"" + e.getMessage() + "\"}");
    }

    // Aggregated Eureka Service Discovery & LoadBalancer status
    public Map<String, Object> getAggregatedStatus() {
        Map<String, Object> status = new HashMap<>();
        List<String> services = DC.getServices();
        Map<String, Object> serviceMap = new HashMap<>();
        for (String s : services) {
            List<ServiceInstance> instances = DC.getInstances(s);
            Map<String, Object> info = new HashMap<>();
            info.put("instanceCount", instances.size());
            info.put("instances", instances.stream().map(i -> i.getUri().toString()).toList());
            info.put("status", instances.isEmpty() ? "DOWN" : "UP");
            serviceMap.put(s, info);
        }
        status.put("eurekaStatus", "CONNECTED");
        status.put("loadBalancerEnabled", loadBalancerClient != null);
        status.put("services", serviceMap);
        status.put("totalServicesRegistered", services.size());
        status.put("timestamp", java.time.Instant.now().toString());
        return status;
    }
}
