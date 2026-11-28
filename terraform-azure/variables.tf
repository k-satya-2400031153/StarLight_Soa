variable "location" {
  description = "Azure region allowed on your Azure for Students subscription"
  type        = string
  default     = "indiasouthcentral"
}

variable "resource_group_name" {
  description = "Azure Resource Group name"
  type        = string
  default     = "starlight-soa-rg"
}

variable "project_name" {
  description = "Resource name prefix"
  type        = string
  default     = "starlight-soa"
}

variable "vm_size" {
  description = "Azure VM size (Standard_B2s = 2 vCPU / 4GB, Standard_B2ms = 2 vCPU / 8GB)"
  type        = string
  default     = "Standard_B2s"
}

variable "repo_url" {
  description = "GitHub repository URL"
  type        = string
  default     = "https://github.com/k-satya-2400031153/StarLight_Soa.git"
}

variable "db_password" {
  description = "PostgreSQL password"
  type        = string
  sensitive   = true
  default     = "root"
}

variable "jwt_secret" {
  description = "HMAC-SHA JWT signing secret (at least 64 characters)"
  type        = string
  sensitive   = true
  default     = "qwertyuiopasdfghjklzxcvbnmQWERTYUIOPLKJHGFDSAZXCVBNM1234567890"
}
