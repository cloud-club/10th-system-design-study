locals {
  monitoring = "${path.module}/../../monitoring"
  prom_config = yamlencode({
    global = { scrape_interval = "5s", scrape_timeout = "4s" }
    scrape_configs = [{
      job_name = "traffic-be", metrics_path = "/actuator/prometheus"
      static_configs = [for team in sort(tolist(local.teams)) : {
        targets = ["be.${team}:8080"], labels = { team = upper(trimprefix(team, "team-")) }
      }]
    }]
  })
  ops_apps = {
    prometheus = {
      image = "prom/prometheus:v3.16.0", port = 9090
      args  = ["--config.file=/etc/prometheus/prometheus.yml", "--storage.tsdb.path=/prometheus", "--web.enable-remote-write-receiver"]
      env   = {}
      files = { "prometheus.yml" = "/etc/prometheus/prometheus.yml" }
    }
    grafana = {
      image = "grafana/grafana:13.3.2", port = 3000, args = []
      env   = { GF_AUTH_ANONYMOUS_ENABLED = "true", GF_AUTH_ANONYMOUS_ORG_ROLE = "Viewer", GF_DASHBOARDS_DEFAULT_HOME_DASHBOARD_PATH = "/etc/grafana/challenge-dashboards/store.json" }
      files = {
        "datasource.yaml" = "/etc/grafana/provisioning/datasources/prometheus.yaml"
        "dashboard.yaml"  = "/etc/grafana/provisioning/dashboards/challenge.yaml"
        "store.json"      = "/etc/grafana/challenge-dashboards/store.json"
      }
    }
    load-runner = {
      image = "${var.registry_host}/traffic-challenge-load-runner:${var.image_tag}", port = 8090, args = []
      env   = { for team in local.teams : "TEAM_${upper(trimprefix(team, "team-"))}_URL" => "http://be.${team}:8080" }
      files = {}
    }
  }
}

resource "kubernetes_config_map_v1" "monitoring" {
  metadata {
    name      = "monitoring"
    namespace = kubernetes_namespace_v1.ops.metadata[0].name
  }
  data = {
    "prometheus.yml"  = local.prom_config
    "datasource.yaml" = file("${local.monitoring}/grafana/provisioning/datasources/prometheus.yaml")
    "dashboard.yaml"  = file("${local.monitoring}/grafana/provisioning/dashboards/challenge.yaml")
    "store.json"      = file("${local.monitoring}/grafana/dashboards/store.json")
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
          config_map { name = kubernetes_config_map_v1.monitoring.metadata[0].name }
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
