package com.proyecto.servicios.service.Impl;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmailServiceImplTest {

    @Test
    void ticketDeCompraFallidaMuestraNumeroAutorizacionMenosUno() {
        EmailServiceImpl emailService = new EmailServiceImpl(null);

        String html = ReflectionTestUtils.invokeMethod(
                emailService,
                "construirHtmlMovimiento",
                "Cliente Prueba",
                "Telcel - Recarga 100",
                "5577777777",
                "$100.00 MXN",
                "upc-123",
                "-1",
                "FALLIDA",
                "01/12/2026 17:45:00",
                null
        );

        assertTrue(html.contains("Número de Autorización:"));
        assertTrue(html.contains("<strong>-1</strong>"));
    }

    @Test
    void ticketDeCompraFallidaFuerzaMenosUnoAunqueAutorizacionLlegueNula() {
        EmailServiceImpl emailService = new EmailServiceImpl(null);

        String html = ReflectionTestUtils.invokeMethod(
                emailService,
                "construirHtmlMovimiento",
                "Cliente Prueba",
                "Telcel - Recarga 100",
                "5577777777",
                "$100.00 MXN",
                "upc-123",
                "N/A",
                "FALLIDA",
                "01/12/2026 17:45:00",
                null
        );

        assertTrue(html.contains("Número de Autorización:"));
        assertTrue(html.contains("<strong>-1</strong>"));
    }

    @Test
    void ticketDeCompraAprobadaMuestraNumeroAutorizacionReal() {
        EmailServiceImpl emailService = new EmailServiceImpl(null);

        String html = ReflectionTestUtils.invokeMethod(
                emailService,
                "construirHtmlMovimiento",
                "Cliente Prueba",
                "Telcel - Recarga 100",
                "5577777777",
                "$100.00 MXN",
                "upc-123",
                "100048015",
                "APROBADA",
                "01/12/2026 17:45:00",
                null
        );

        assertTrue(html.contains("Número de Autorización:"));
        assertTrue(html.contains("<strong>100048015</strong>"));
        assertFalse(html.contains("<strong>-1</strong>"));
    }
}
