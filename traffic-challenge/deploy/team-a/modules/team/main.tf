variable "storefront_image_tag" {
  type    = string
  default = null
}
terraform {
  required_providers {
    kubernetes = { source = "hashicorp/kubernetes" }
  }
}

variable "team" { type = string }
variable "image_prefix" { type = string }
variable "image_tag" { type = string }
variable "storage_class" { type = string }
variable "payment_worker" { type = string }

locals {
  payment_ns = "${var.team}-payment"
  apps = {
    db = {
      image        = "mysql:8.4", port = 3306, ns = var.team, worker = var.team
      env          = { MYSQL_DATABASE = "traffic", MYSQL_USER = "traffic", MYSQL_RANDOM_ROOT_PASSWORD = "yes" }
      password_env = "MYSQL_PASSWORD", mount = "/var/lib/mysql", health = null
      cpu          = "1", memory = "512Mi"
    }
    payment = {
      image = "${var.image_prefix}-payment:${var.image_tag}", port = 8000, ns = local.payment_ns, worker = var.payment_worker
      env   = { PAYMENT_STARTS_PER_SECOND = "200" }, password_env = null, mount = "/data", health = "/health"
      cpu   = "1", memory = "128Mi"
    }
    be = {
      image = "${var.image_prefix}-be:${var.image_tag}", port = 8080, ns = var.team, worker = var.team
      env = {
        SPRING_DATASOURCE_URL                      = "jdbc:mysql://db:3306/traffic?allowPublicKeyRetrieval=true&sslMode=DISABLED"
        SPRING_DATASOURCE_USERNAME                 = "traffic"
        SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE = "10"
        SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE      = "5"
        SERVER_TOMCAT_THREADS_MAX                  = "50"
        SERVER_TOMCAT_THREADS_MIN_SPARE            = "10"
        PAYMENT_BASE_URL                           = "http://payment.${local.payment_ns}:8000"
      }
      password_env = "SPRING_DATASOURCE_PASSWORD", mount = null, health = "/actuator/health"
      cpu          = "1", memory = "512Mi"
    }
    fe = {
      image = "${var.image_prefix}-fe:${var.image_tag}", port = 80, ns = var.team, worker = var.team
      env   = {}, password_env = null, mount = null, health = "/"
      cpu   = "1", memory = "32Mi"
    }
  }
}

resource "kubernetes_namespace_v1" "space" {
  for_each = toset([var.team, local.payment_ns])
  metadata { name = each.key }
}

resource "kubernetes_persistent_volume_claim_v1" "data" {
  for_each = { for k, v in local.apps : k => v if v.mount != null }
  metadata {
    name      = "${each.key}-data"
    namespace = kubernetes_namespace_v1.space[each.value.ns].metadata[0].name
  }
  lifecycle {
    ignore_changes = [
      metadata[0].annotations["cluster.meta.x-k8s.io/name"],
      metadata[0].annotations["tenant.meta.x-k8s.io/id"]
    ]
  }
  wait_until_bound = false
  spec {
    access_modes       = ["ReadWriteOnce"]
    storage_class_name = var.storage_class
    resources {
      requests = { storage = each.key == "db" ? "5Gi" : "1Gi" }
    }
  }
}

resource "kubernetes_service_v1" "app" {
  for_each = local.apps
  metadata {
    name      = each.key
    namespace = kubernetes_namespace_v1.space[each.value.ns].metadata[0].name
  }
  spec {
    selector = { app = each.key }
    port {
      port        = each.value.port
      target_port = each.value.port
    }
  }
}

resource "kubernetes_deployment_v1" "app" {
  for_each = local.apps
  metadata {
    name      = each.key
    namespace = kubernetes_namespace_v1.space[each.value.ns].metadata[0].name
  }
  spec {
    replicas = 1
    selector { match_labels = { app = each.key } }
    strategy { type = each.value.mount == null ? "RollingUpdate" : "Recreate" }
    template {
      metadata { labels = { app = each.key } }
      spec {
        automount_service_account_token = false
        node_selector                   = { "challenge-worker" = each.value.worker }
        toleration {
          key      = "dedicated"
          operator = "Equal"
          value    = each.value.worker
          effect   = "NoSchedule"
        }
        image_pull_secrets { name = "gabia-pull" }
        container {
          name  = each.key
          image = var.storefront_image_tag != null && contains(["fe", "be"], each.key) ? "${var.image_prefix}-${each.key}:${var.storefront_image_tag}" : each.value.image
          port { container_port = each.value.port }
          resources {
            requests = { cpu = each.value.cpu, memory = each.value.memory }
            limits   = each.key == "be" ? { cpu = "1" } : {}
          }
          dynamic "env" {
            for_each = each.value.env
            content {
              name  = env.key
              value = env.value
            }
          }
          dynamic "env" {
            for_each = each.value.password_env == null ? [] : [each.value.password_env]
            content {
              name = env.value
              value_from {
                secret_key_ref {
                  name = "store-db"
                  key  = "password"
                }
              }
            }
          }
          readiness_probe {
            dynamic "http_get" {
              for_each = each.value.health == null ? [] : [each.value.health]
              content {
                path = http_get.value
                port = each.value.port
              }
            }
            dynamic "exec" {
              for_each = each.key == "db" ? [1] : []
              content { command = ["sh", "-ec", "MYSQL_PWD=$MYSQL_PASSWORD mysql -h 127.0.0.1 -u traffic traffic -e 'SELECT 1'"] }
            }
            period_seconds  = 5
            timeout_seconds = 3
          }
          dynamic "volume_mount" {
            for_each = each.value.mount == null ? [] : [each.value.mount]
            content {
              name       = "data"
              mount_path = volume_mount.value
            }
          }
        }
        dynamic "volume" {
          for_each = each.value.mount == null ? [] : [each.key]
          content {
            name = "data"
            persistent_volume_claim {
              claim_name = kubernetes_persistent_volume_claim_v1.data[volume.value].metadata[0].name
            }
          }
        }
      }
    }
  }
  depends_on = [kubernetes_service_v1.app]
}
