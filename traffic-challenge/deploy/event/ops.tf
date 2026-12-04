locals {
  monitoring  = "${path.module}/../../monitoring"
  prom_config = file("${local.monitoring}/prometheus-kubernetes-base.yaml")
  ops_apps = {
    prometheus = {
      image = "prom/prometheus:v3.16.0", port = 9090
      args  = ["--config.file=/etc/prometheus/prometheus.yml", "--storage.tsdb.path=/prometheus", "--web.enable-remote-write-receiver"]
      env   = {}
      files = { "prometheus.yml" = "/etc/prometheus/prometheus.yml" }
    }
    grafana = {
      image = "grafana/grafana:13.3.2", port = 3000, args = []
      env   = { GF_SERVER_ROOT_URL = "https://1.201.114.63:8082/grafana/", GF_SERVER_SERVE_FROM_SUB_PATH = "true", GF_AUTH_ANONYMOUS_ENABLED = "true", GF_AUTH_ANONYMOUS_ORG_ROLE = "Viewer", GF_DASHBOARDS_DEFAULT_HOME_DASHBOARD_PATH = "/etc/grafana/challenge-dashboards/store.json" }
      files = {
        "datasource.yaml" = "/etc/grafana/provisioning/datasources/prometheus.yaml"
        "dashboard.yaml"  = "/etc/grafana/provisioning/dashboards/challenge.yaml"
        "operator.json"   = "/etc/grafana/challenge-dashboards/operator.json"
        "store.json"      = "/etc/grafana/challenge-dashboards/store.json"
        "use.json"        = "/etc/grafana/challenge-dashboards/use.json"
        "team-c.json"     = "/etc/grafana/challenge-dashboards/team-c.json"
        "team-b.json"     = "/etc/grafana/challenge-dashboards/team-b.json"
        "team-a.json"     = "/etc/grafana/challenge-dashboards/team-a.json"
      }
    }
    load-runner = {
      image = "${var.registry_host}/traffic-challenge-load-runner:${var.image_tag}", port = 8090, args = []
      env   = { for team in local.teams : "TEAM_${upper(trimprefix(team, "team-"))}_URL" => "http://be.${team}:8080" }
      files = { scripts = "/app/scripts" }
    }
  }
}

resource "kubernetes_config_map_v1" "monitoring" {
  metadata {
    name      = "monitoring"
    namespace = kubernetes_namespace_v1.ops.metadata[0].name
  }
  data = {
    "normal-live.js"     = file("${path.module}/../../load-runner/scripts/normal-live.js")
    "surge-live.js"      = file("${path.module}/../../load-runner/scripts/surge-live.js")
    "store-visit.js"     = file("${path.module}/../../load-runner/scripts/lib/store-visit.js")
    "prometheus.yml"     = local.prom_config
    "use-prometheus.yml" = file("${local.monitoring}/prometheus-kubernetes.json")
    "datasource.yaml"    = file("${local.monitoring}/grafana/provisioning/datasources/prometheus.yaml")
    "dashboard.yaml"     = file("${local.monitoring}/grafana/provisioning/dashboards/challenge.yaml")
    "operator.json"      = file("${local.monitoring}/grafana/dashboards/operator.json")
    "store.json"         = file("${local.monitoring}/grafana/dashboards/store.json")
    "use.json"           = file("${local.monitoring}/grafana/dashboards/use.json")
    "team-c.json"        = file("${local.monitoring}/grafana/dashboards/team-c.json")
    "team-b.json"        = file("${local.monitoring}/grafana/dashboards/team-b.json")
    "team-a.json"        = file("${local.monitoring}/grafana/dashboards/team-a.json")
  }
}

resource "kubernetes_deployment_v1" "ops" {
  for_each = local.ops_apps
  metadata {
    name      = each.key
    namespace = kubernetes_namespace_v1.ops.metadata[0].name
  }
  spec {
    replicas = 1
    strategy {
      type = "RollingUpdate"
      rolling_update {
        max_surge       = "0"
        max_unavailable = "1"
      }
    }
    selector { match_labels = { app = each.key } }
    template {
      metadata {
        labels      = { app = each.key }
        annotations = { "config-sha" = sha256(jsonencode(kubernetes_config_map_v1.monitoring.data)) }
      }
      spec {
        node_selector                   = { "challenge-worker" = "ops" }
        automount_service_account_token = false
        image_pull_secrets { name = "gabia-pull" }
        container {
          name  = each.key
          image = each.value.image
          args  = each.value.args
          resources { requests = { cpu = "1" } }
          port { container_port = each.value.port }
          readiness_probe {
            tcp_socket { port = each.value.port }
          }
          dynamic "env" {
            for_each = each.value.env
            content {
              name  = env.key
              value = env.value
            }
          }
          dynamic "volume_mount" {
            for_each = each.value.files
            content {
              name       = "config"
              mount_path = volume_mount.value
              sub_path   = volume_mount.key
              read_only  = true
            }
          }
        }
        volume {
          name = "config"
          config_map {
            name = kubernetes_config_map_v1.monitoring.metadata[0].name
            dynamic "items" {
              for_each = each.key == "load-runner" ? {
                "normal-live.js" = "scripts/normal-live.js"
                "surge-live.js"  = "scripts/surge-live.js"
                "store-visit.js" = "scripts/lib/store-visit.js"
              } : {}
              content {
                key  = items.key
                path = items.value
              }
            }
          }
        }
      }
    }
  }
}

resource "kubernetes_service_v1" "ops" {
  for_each = local.ops_apps
  metadata {
    name      = each.key
    namespace = kubernetes_namespace_v1.ops.metadata[0].name
  }
  spec {
    selector = { app = each.key }
    port {
      port        = each.value.port
      target_port = each.value.port
    }
  }
}

resource "kubernetes_network_policy_v1" "ops_ingress" {
  metadata {
    name      = "ops-only"
    namespace = kubernetes_namespace_v1.ops.metadata[0].name
  }
  spec {
    pod_selector {}
    policy_types = ["Ingress"]
    ingress {
      from {
        pod_selector {}
      }
    }
  }
}
