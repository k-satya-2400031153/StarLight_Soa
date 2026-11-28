variable "aws_region" {
  description = "AWS region for Starlight deployment"
  type        = string
  default     = "ap-south-1"
}

variable "project_name" {
  description = "Resource prefix for tagging"
  type        = string
  default     = "starlight-soa"
}

variable "instance_type" {
  description = "EC2 instance size running all 7 containers"
  type        = string
  default     = "t3.medium"
}

variable "repo_url" {
  description = "GitHub repository URL"
  type        = string
  default     = "https://github.com/k-satya-2400031153/StarLight_Soa.git"
}

variable "key_name" {
  description = "Optional EC2 SSH key pair name"
  type        = string
  default     = ""
}

variable "ssh_cidr" {
  description = "CIDR block allowed for SSH"
  type        = string
  default     = "0.0.0.0/0"
}

variable "db_password" {
  description = "PostgreSQL password"
  type        = string
  sensitive   = true
  default     = "root"
}

variable "jwt_secret" {
  description = "HMAC-SHA JWT signing secret (at least 64 chars)"
  type        = string
  sensitive   = true
  default     = "qwertyuiopasdfghjklzxcvbnmQWERTYUIOPLKJHGFDSAZXCVBNM1234567890"
}
