import 'package:flutter/material.dart';

/// Compact, local market time for operational receipts. The instant remains UTC in data.
String mindMarketTime(DateTime? instant) {
  if (instant == null) return 'Not reported';
  final ist = instant.toUtc().add(const Duration(hours: 5, minutes: 30));
  String two(int n) => n.toString().padLeft(2, '0');
  return '${two(ist.day)}/${two(ist.month)} ${two(ist.hour)}:${two(ist.minute)} IST';
}

const mindLiveMint = Color(0xFF00E5A0);
