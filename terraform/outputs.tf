output "instance_public_ip" {
  description = "Public IP address of the Starlight EC2 host"
  value       = aws_instance.starlight_app.public_ip
}

output "frontend_url" {
  description = "Live Starlight Frontend URL"
  value       = "http://${aws_instance.starlight_app.public_ip}"
}

output "gateway_swagger_url" {
  description = "Live Centralized Swagger UI URL"
  value       = "http://${aws_instance.starlight_app.public_ip}:8765/swagger-ui/index.html"
}

output "eureka_dashboard_url" {
  description = "Live Eureka Service Discovery URL"
  value       = "http://${aws_instance.starlight_app.public_ip}:8761"
}
