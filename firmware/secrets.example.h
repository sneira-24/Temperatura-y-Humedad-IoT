/*
 * Plantilla de credenciales locales para el firmware ESP32 (NO subir secrets.h al repositorio).
 * Copie este archivo como "secrets.h" en la misma carpeta "firmware/" y complete sus credenciales,
 * o deje sin secrets.h y aprovisione por consola Serial al primer arranque (almacenado en NVS).
 */
#pragma once

#define WIFI_SSID_SECRET      "REEMPLAZAR_SSID_WIFI"
#define WIFI_PASSWORD_SECRET  "REEMPLAZAR_CLAVE_WIFI"
#define IOT_AUTH_TOKEN_SECRET "REEMPLAZAR_TOKEN_SESION"
