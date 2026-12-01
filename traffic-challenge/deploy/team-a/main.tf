terraform {
  required_version = ">= 1.7, < 2.0"
  required_providers {
    kubernetes = {
      source  = "hashicorp/kubernetes"
      version = "~> 2.38"
    }
  }
}

variable "kubeconfig_path" {
  type = string
}
variable "kube_context" {
  type = string
}
variable "registry_host" {
  type = string
  validation {
    condition     = can(regex("^[A-Za-z0-9.-]+$", var.registry_host))
    error_message = "Use the pull endpoint hostname without scheme or path."
  }
}
variable "image_tag" {
  type = string
  validation {
    condition     = can(regex("^[a-f0-9]{40}$", var.image_tag))
    error_message = "Use the full commit SHA published by the image workflow."
  }
}
variable "storage_class" {
  type    = string
  default = null
}
variable "payment_on_ops_worker" {
  type    = bool
  default = false
}

provider "kubernetes" {
  config_path    = pathexpand(var.kubeconfig_path)
  config_context = var.kube_context
}

module "team_a" {
  source         = "./modules/team"
  team           = "team-a"
  image_prefix   = "${var.registry_host}/traffic-challenge"
  image_tag      = var.image_tag
  storage_class  = var.storage_class
  payment_worker = var.payment_on_ops_worker ? "ops-payment" : "team-a"
}
