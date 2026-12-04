# Exporter credentials are provisioned by scripts/setup-mysql-exporters.py, never stored in Terraform state.
resource "kubernetes_manifest" "use_monitoring" {
  for_each   = { for item in jsondecode(file("${path.module}/../../monitoring/use-resources.json")) : "${item.kind}-${item.metadata.name}" => item }
  manifest   = each.value
  depends_on = [kubernetes_namespace_v1.ops]
}
