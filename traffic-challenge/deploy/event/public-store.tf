locals {
  store_ports = { team-a = 8081, team-b = 8082, team-c = 8083 }
  node_ports  = { team-a = 32624, team-b = 32220, team-c = 32349 }
  proxy_label = { app = "public-store" }
  public_scenarios = [for name in ["normal-live", "surge-live"] : {
    file        = "${name}.js"
    title       = regex("(?m)^// @title ([^\n]+)", file("${path.module}/../../load-runner/scripts/${name}.js"))[0]
    description = regex("(?m)^// @description ([^\n]+)", file("${path.module}/../../load-runner/scripts/${name}.js"))[0]
  }]
  proxy_config = join("\n", [for team, port in local.store_ports : <<-NGINX
    server {
      listen ${team == "team-b" ? "127.0.0.1:18082" : tostring(port)};
      absolute_redirect off;
      location = /ops.html {
        if ($args = "") {
          return 302 "/ops.html?a=http://$host&b=http://$host:8082&c=http://$host:8083";
        }
        proxy_pass http://fe.${team}.svc.cluster.local:80;
      }
      location = /traffic.js {
        alias /etc/nginx/conf.d/public-scenarios.js;
        default_type application/javascript;
        add_header Cache-Control "no-cache";
      }
      location = /healthz { return 200 "ok"; }
      location / {
        proxy_pass http://fe.${team}.svc.cluster.local:80;
        proxy_read_timeout 120s;
        proxy_set_header Host $host;
      }
    }
  NGINX
  ])
}

resource "kubernetes_config_map_v1" "public_store" {
  metadata {
    name      = "public-store"
    namespace = kubernetes_namespace_v1.ops.metadata[0].name
  }
  data = {
    "default.conf"  = local.proxy_config
    "operator.conf" = file("${path.module}/operator.conf")
    "gateway-main"  = file("${path.module}/gateway-nginx.conf")
    "operator-html" = replace(replace(replace(file("${path.module}/../../traffic-challenge-fe/ops.html"), "<script src=\"./ops.js\" defer></script>", ""), "href=\"#comparison\"", "href=\"http://1.201.114.63/ops.html#comparison\""), "class=\"store-link\" href=\"./\"", "class=\"store-link\" href=\"http://1.201.114.63/\"")
    "operator-css"  = file("${path.module}/../../traffic-challenge-fe/ops.css")
    "store-css"     = file("${path.module}/../../traffic-challenge-fe/styles.css")
    "operator-js"   = join("\n", ["window.operatorRunner = '/runner';", file("${path.module}/../../traffic-challenge-fe/traffic.js")])
    "public-scenarios.js" = templatefile("${path.module}/public-scenarios.js.tftpl", {
      scenarios  = jsonencode(local.public_scenarios)
      controller = file("${path.module}/../../traffic-challenge-fe/traffic.js")
    })
  }
}

resource "kubernetes_deployment_v1" "public_store" {
  metadata {
    name      = "public-store"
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
    selector { match_labels = local.proxy_label }
    template {
      metadata {
        labels      = local.proxy_label
        annotations = { "config-sha" = sha256(jsonencode(kubernetes_config_map_v1.public_store.data)) }
      }
      spec {
        automount_service_account_token = false
        node_selector                   = { "challenge-worker" = "ops" }
        volume {
          name = "config"
          config_map {
            name = kubernetes_config_map_v1.public_store.metadata[0].name
            dynamic "items" {
              for_each = {
                "default.conf" = "default.conf", "public-scenarios.js" = "public-scenarios.js", "operator.conf" = "operator.conf",
                "gateway-main" = "gateway-main", "operator-html" = "operator/ops.html", "operator-css" = "operator/ops.css", "store-css" = "operator/styles.css", "operator-js" = "operator/traffic.js"
              }
              content {
                key  = items.key
                path = items.value
              }
            }
          }
        }
        volume {
          name = "operator-access"
          secret { secret_name = "ops-console-access" }
        }
        container {
          name  = "nginx"
          image = "nginx:stable-alpine"
          args  = ["nginx", "-c", "/etc/nginx/conf.d/gateway-main", "-g", "daemon off;"]
          resources { requests = { cpu = "1", memory = "32Mi" } }
          volume_mount {
            name       = "config"
            mount_path = "/etc/nginx/conf.d"
            read_only  = true
          }
          volume_mount {
            name       = "operator-access"
            mount_path = "/etc/ops-access"
            read_only  = true
          }
          readiness_probe {
            http_get {
              path = "/healthz"
              port = 8081
            }
          }
        }
      }
    }
  }
}

resource "kubernetes_network_policy_v1" "public_store" {
  metadata {
    name      = "public-store"
    namespace = kubernetes_namespace_v1.ops.metadata[0].name
  }
  spec {
    pod_selector { match_labels = local.proxy_label }
    policy_types = ["Ingress"]
    ingress {
      dynamic "ports" {
        for_each = merge(local.store_ports, { operator = 8443 })
        content {
          port     = ports.value
          protocol = "TCP"
        }
      }
    }
  }
}

resource "kubernetes_service_v1" "public_store" {
  metadata {
    name      = "public-store"
    namespace = kubernetes_namespace_v1.ops.metadata[0].name
    annotations = {
      "loadbalancer.openstack.org/flavor-id"         = "adc12270-f56a-4ef1-bb00-429aad71ef6e"
      "loadbalancer.openstack.org/availability-zone" = "KR1-Zone1-LB"
    }
  }
  spec {
    type     = "LoadBalancer"
    selector = local.proxy_label
    dynamic "port" {
      for_each = local.store_ports
      content {
        name        = port.key
        port        = port.key == "team-a" ? 80 : port.value
        node_port   = local.node_ports[port.key]
        target_port = port.value
      }
    }
    port {
      name        = "ops-https"
      port        = 443
      target_port = 8443
    }
  }
  depends_on = [kubernetes_deployment_v1.public_store, kubernetes_network_policy_v1.public_store]
}
