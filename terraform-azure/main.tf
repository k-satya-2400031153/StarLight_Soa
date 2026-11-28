terraform {
  required_version = ">= 1.5.0"

  required_providers {
    azurerm = {
      source  = "hashicorp/azurerm"
      version = "~> 3.116"
    }
    random = {
      source  = "hashicorp/random"
      version = "~> 3.6"
    }
    tls = {
      source  = "hashicorp/tls"
      version = "~> 4.0"
    }
  }
}

provider "azurerm" {
  features {}
}

resource "random_string" "suffix" {
  length  = 6
  special = false
  upper   = false
}

resource "tls_private_key" "ssh" {
  algorithm = "RSA"
  rsa_bits  = 4096
}

resource "azurerm_resource_group" "starlight" {
  name     = var.resource_group_name
  location = var.location
}

resource "azurerm_virtual_network" "starlight" {
  name                = "${var.project_name}-vnet"
  address_space       = ["10.30.0.0/16"]
  location            = azurerm_resource_group.starlight.location
  resource_group_name = azurerm_resource_group.starlight.name
}

resource "azurerm_subnet" "starlight" {
  name                 = "${var.project_name}-subnet"
  resource_group_name  = azurerm_resource_group.starlight.name
  virtual_network_name = azurerm_virtual_network.starlight.name
  address_prefixes     = ["10.30.1.0/24"]
}

resource "azurerm_public_ip" "starlight" {
  name                = "${var.project_name}-pip"
  location            = azurerm_resource_group.starlight.location
  resource_group_name = azurerm_resource_group.starlight.name
  allocation_method   = "Static"
  sku                 = "Standard"
  domain_name_label   = "starlight-${random_string.suffix.result}"
}

resource "azurerm_network_security_group" "starlight" {
  name                = "${var.project_name}-nsg"
  location            = azurerm_resource_group.starlight.location
  resource_group_name = azurerm_resource_group.starlight.name

  security_rule {
    name                       = "AllowHTTP"
    priority                   = 100
    direction                  = "Inbound"
    access                     = "Allow"
    protocol                   = "Tcp"
    source_port_range          = "*"
    destination_port_range     = "80"
    source_address_prefix      = "*"
    destination_address_prefix = "*"
  }

  security_rule {
    name                       = "AllowGatewaySwagger"
    priority                   = 110
    direction                  = "Inbound"
    access                     = "Allow"
    protocol                   = "Tcp"
    source_port_range          = "*"
    destination_port_range     = "8765"
    source_address_prefix      = "*"
    destination_address_prefix = "*"
  }

  security_rule {
    name                       = "AllowEureka"
    priority                   = 120
    direction                  = "Inbound"
    access                     = "Allow"
    protocol                   = "Tcp"
    source_port_range          = "*"
    destination_port_range     = "8761"
    source_address_prefix      = "*"
    destination_address_prefix = "*"
  }

  security_rule {
    name                       = "AllowSSH"
    priority                   = 130
    direction                  = "Inbound"
    access                     = "Allow"
    protocol                   = "Tcp"
    source_port_range          = "*"
    destination_port_range     = "22"
    source_address_prefix      = "*"
    destination_address_prefix = "*"
  }
}

resource "azurerm_network_interface" "starlight" {
  name                = "${var.project_name}-nic"
  location            = azurerm_resource_group.starlight.location
  resource_group_name = azurerm_resource_group.starlight.name

  ip_configuration {
    name                          = "internal"
    subnet_id                     = azurerm_subnet.starlight.id
    private_ip_address_allocation = "Dynamic"
    public_ip_address_id          = azurerm_public_ip.starlight.id
  }
}

resource "azurerm_network_interface_security_group_association" "starlight" {
  network_interface_id      = azurerm_network_interface.starlight.id
  network_security_group_id = azurerm_network_security_group.starlight.id
}

resource "azurerm_linux_virtual_machine" "starlight" {
  name                = "${var.project_name}-vm"
  resource_group_name = azurerm_resource_group.starlight.name
  location            = azurerm_resource_group.starlight.location
  size                = var.vm_size
  admin_username      = "azureuser"
  network_interface_ids = [
    azurerm_network_interface.starlight.id,
  ]

  admin_ssh_key {
    username   = "azureuser"
    public_key = tls_private_key.ssh.public_key_openssh
  }

  os_disk {
    caching              = "ReadWrite"
    storage_account_type = "Standard_LRS"
    disk_size_gb         = 30
  }

  source_image_reference {
    publisher = "Canonical"
    offer     = "0001-com-ubuntu-server-jammy"
    sku       = "22_04-lts-gen2"
    version   = "latest"
  }

  custom_data = base64encode(<<-EOF
              #!/bin/bash
              set -e

              # Add 2GB swap so 5 Spring Boot containers + Postgres run smoothly on B2s/B2ms
              fallocate -l 2G /swapfile
              chmod 600 /swapfile
              mkswap /swapfile
              swapon /swapfile
              echo '/swapfile none swap sw 0 0' >> /etc/fstab

              # Install Docker Engine + Docker Compose v2 plugin + Git
              apt-get update -y
              apt-get install -y curl git ca-certificates
              curl -fsSL https://get.docker.com | sh
              systemctl enable docker
              systemctl start docker

              # Clone Starlight SOA repository and launch all 7 containers
              rm -rf /opt/starlight
              git clone "${var.repo_url}" /opt/starlight
              cd /opt/starlight

              cat <<EOT > .env
              DB_NAME=starlight
              DB_USERNAME=postgres
              DB_PASSWORD=${var.db_password}
              JWT_SECRET=${var.jwt_secret}
              CORS_ALLOWED_ORIGINS=*
              EOT

              docker compose up -d --build
              EOF
  )
}
