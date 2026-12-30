package id.instrumen.android.di

import org.koin.dsl.module

/**
 * Modul komposisi root aplikasi (P0: kosong). Binding per modul/layer
 * ditambahkan di fase masing-masing (network P1, database/storage P2).
 */
val appModule = module { }
