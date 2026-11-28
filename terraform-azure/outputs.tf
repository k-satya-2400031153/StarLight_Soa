output "public_ip" {
  description = "Public IP address of the Starlight Azure VM"
  value       = azurerm_public_ip.starlight.ip_address
}

output "fqdn" {
  description = "Azure-assigned DNS name for the VM"
  value       = azurerm_public_ip.starlight.fqdn
}

output "frontend_url" {
  description = "Live Starlight Frontend URL (wait ~4-5 mins after apply for Docker build)"
  value       = "http://${azurerm_public_ip.starlight.ip_address}"
}

output "swagger_ui_url" {
  description = "Live Centralized Swagger UI URL"
  value       = "http://${azurerm_public_ip.starlight.ip_address}/swagger-ui/index.html"
}

output "gateway_swagger_url" {
  description = "Direct Gateway Swagger UI URL"
  value       = "http://${azurerm_public_ip.starlight.ip_address}:8765/swagger-ui/index.html"
}

output "eureka_dashboard_url" {
  description = "Live Eureka Service Discovery URL"
  value       = "http://${azurerm_public_ip.starlight.ip_address}:8761"
}
