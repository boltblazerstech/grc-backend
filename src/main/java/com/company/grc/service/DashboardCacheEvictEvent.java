package com.company.grc.service;

/**
 * Lightweight application event published after vendor GST / MSME / GSTR-7 mutations
 * so GrcCalculationService evicts its cached Dashboard snapshot immediately.
 */
public record DashboardCacheEvictEvent(String reason) {
}
