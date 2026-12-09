terraform {
  backend "azurerm" {}

  required_providers {
    azurerm = {
      source  = "hashicorp/azurerm"
      version = "4.81"
    }
    random = {
      source = "hashicorp/random"
      version = "3.9.1"
    }
    azuread = {
      source  = "hashicorp/azuread"
      version = "3.10.0"
    }
    azapi = {
      source  = "Azure/azapi"
      version = "2.14.0"
    }
  }
}
