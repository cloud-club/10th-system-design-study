output "team_namespace" {
  value = kubernetes_namespace_v1.space[var.team].metadata[0].name
}

output "payment_namespace" {
  value = kubernetes_namespace_v1.space[local.payment_ns].metadata[0].name
}
