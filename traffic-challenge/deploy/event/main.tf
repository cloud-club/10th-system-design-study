variable "storefront_image_tag" {
  type    = string
  default = null
}
terraform {
  required_version = ">= 1.7, < 2.0"
  required_providers {
    kubernetes = { source = "hashicorp/kubernetes", version = "~> 2.38" }
  }
}

variable "kubeconfig_path" { type = string }
variable "registry_host" { type = string }
variable "image_tag" {
  type = string
  validation {
    condition     = can(regex("^[a-f0-9]{40}$", var.image_tag))
    error_message = "Supply the published baseline commit SHA."
  }
}
variable "storage_class" {
  type    = string
  default = null
}

provider "kubernetes" {
  config_path = pathexpand(var.kubeconfig_path)
}

locals {
  teams = toset(["team-a", "team-b", "team-c"])
}

module "store" {
  for_each             = local.teams
  source               = "../team-a/modules/team"
  team                 = each.key
  image_prefix         = "${var.registry_host}/traffic-challenge"
  image_tag            = var.image_tag
  storefront_image_tag = var.storefront_image_tag
  storage_class        = var.storage_class
  payment_worker       = "ops"
}

resource "kubernetes_namespace_v1" "ops" {
  metadata { name = "ops" }
}

resource "kubernetes_service_account_v1" "cd" {
  for_each = local.teams
  metadata {
    name      = "store-deployer"
    namespace = each.key
  }
  automount_service_account_token = false
}

resource "kubernetes_role_v1" "cd" {
  for_each = local.teams
  metadata {
    name      = "store-rollout"
    namespace = each.key
  }
  rule {
    api_groups     = ["apps"]
    resources      = ["deployments"]
    resource_names = ["fe", "be"]
    verbs          = ["get", "patch", "watch", "list"]
  }
}

resource "kubernetes_role_binding_v1" "cd" {
  for_each = local.teams
  metadata {
    name      = "store-rollout"
    namespace = each.key
  }
  role_ref {
    api_group = "rbac.authorization.k8s.io"
    kind      = "Role"
    name      = kubernetes_role_v1.cd[each.key].metadata[0].name
  }
  subject {
    kind      = "ServiceAccount"
    name      = kubernetes_service_account_v1.cd[each.key].metadata[0].name
    namespace = each.key
  }
}

# Team services accept their own namespace and ops (monitoring and k6).
resource "kubernetes_network_policy_v1" "team" {
  for_each = local.teams
  metadata {
    name      = "store-ingress"
    namespace = module.store[each.key].team_namespace
  }
  spec {
    pod_selector {}
    policy_types = ["Ingress"]
    ingress {
      from {
        pod_selector {}
      }
      from {
        namespace_selector { match_labels = { "kubernetes.io/metadata.name" = "ops" } }
      }
    }
  }
}

resource "kubernetes_network_policy_v1" "payment" {
  for_each = local.teams
  metadata {
    name      = "store-payment"
    namespace = module.store[each.key].payment_namespace
  }
  spec {
    pod_selector {}
    policy_types = ["Ingress"]
    ingress {
      from {
        namespace_selector { match_labels = { "kubernetes.io/metadata.name" = each.key } }
        pod_selector { match_labels = { app = "be" } }
      }
      from {
        namespace_selector { match_labels = { "kubernetes.io/metadata.name" = "ops" } }
      }
    }
  }
}
