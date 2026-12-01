package com.proyecto.servicios.service.Impl;

import com.proyecto.servicios.client.GestoPagoTxClient;
import com.proyecto.servicios.entity.auth.Usuario;
import com.proyecto.servicios.entity.gestopago.GestoPagoToken;
import com.proyecto.servicios.entity.pago.EstadoTransaccion;
import com.proyecto.servicios.entity.pago.EventoTransaccion;
import com.proyecto.servicios.entity.pago.Transaccion;
import com.proyecto.servicios.exception.ApiException;
import com.proyecto.servicios.model.CatalogoProductoCache;
import com.proyecto.servicios.model.gestopago.Firma;
import com.proyecto.servicios.model.pago.PagarServicioRequestDto;
import com.proyecto.servicios.model.pago.PagarServicioResponseDto;
import com.proyecto.servicios.model.pago.PagoPendienteDto;
import com.proyecto.servicios.model.pago.PagoRequestDto;
import com.proyecto.servicios.model.pago.TransaccionDto;
import com.proyecto.servicios.model.pago.VerificarReferenciaRequest;
import com.proyecto.servicios.model.pago.VerificarReferenciaResponse;
import com.proyecto.servicios.repositorys.auth.UsuarioRepository;
import com.proyecto.servicios.repositorys.pago.EventoTransaccionRepository;
import com.proyecto.servicios.repositorys.pago.TransaccionRepository;
import com.proyecto.servicios.service.BloqueoIdempotencia;
import com.proyecto.servicios.service.CatalogoConsulta;
import com.proyecto.servicios.service.EmailService;
import com.proyecto.servicios.service.GestoPagoTokenService;
import com.proyecto.servicios.service.HistorialPagosCache;
import org.springframework.test.util.ReflectionTestUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PagosServiceImplTest {

    private static final String XML_SENDTX_EXITO = """
            <?xml version='1.0' encoding='UTF-8'?>
            <AUTORIZACION>
                <ID_TX>1975170643</ID_TX>
                <NUM_AUTORIZACION>100048015</NUM_AUTORIZACION>
                <SALDO>30484.32</SALDO>
                <COMISION>6.0</COMISION>
                <FECHA>12/Mar/2024 15:10:48</FECHA>
                <MONTO>701.99</MONTO>
                <CODIGO_MENSAJE>01</CODIGO_MENSAJE>
                <MENSAJE>Operacion realizada con exito</MENSAJE>
                <REFERENCIA>25720381</REFERENCIA>
            </AUTORIZACION>
            """;
    private static final String XML_SENDTX_CARRIER_DOWN = """
            <?xml version='1.0' encoding='UTF-8'?>
            <AUTORIZACION> <NUM_AUTORIZACION>-1</NUM_AUTORIZACION><CODIGO_MENSAJE>03</CODIGO_MENSAJE><MENSAJE>Por el momento el carrier no responde, favor de intentar mas tarde.</MENSAJE></AUTORIZACION>
            """;
    private static final String XML_CONFIRM_DISPOSITIVO_NO_REGISTRADO = """
            <?xml version='1.0' encoding='UTF-8'?>
            <RESPONSE> <NUM_AUTORIZACION>-1</NUM_AUTORIZACION><MENSAJE><CODIGO>51</CODIGO><TEXTO>Dispositivo no registrado</TEXTO></MENSAJE></RESPONSE>
            """;
    private static final String XML_CONFIRM_EXITO = """
            <?xml version='1.0' encoding='UTF-8'?>
            <RESPONSE>
                <NUM_AUTORIZACION>100024988</NUM_AUTORIZACION>
                <MENSAJE>
                    <CODIGO>06</CODIGO>
                    <TEXTO>La transaccion fue aplicada exitosamente. Autorizacion [100024988] idTicket[291437188]</TEXTO>
                    <ID_TX>291437188</ID_TX>
                </MENSAJE>
            </RESPONSE>
            """;
    private static final String XML_CONFIRM_NO_APLICADA = """
            <?xml version='1.0' encoding='UTF-8'?>
            <RESPONSE>
                <NUM_AUTORIZACION>0</NUM_AUTORIZACION>
                <MENSAJE>
                    <CODIGO>70</CODIGO>
                    <TEXTO>La transaccion no fue aplicada</TEXTO>
                    <ID_TX>-1</ID_TX>
                </MENSAJE>
            </RESPONSE>
            """;

    @Mock
    private GestoPagoTokenService gestoPagoTokenService;
    @Mock
    private GestoPagoTxClient gestoPagoTxClient;
    @Mock
    private TransaccionRepository transaccionRepository;
    @Mock
    private EventoTransaccionRepository eventoTransaccionRepository;
    @Mock
    private CatalogoConsulta catalogoConsulta;
    @Mock
    private BloqueoIdempotencia bloqueoIdempotencia;
    @Mock
    private HistorialPagosCache historialPagosCache;

    private PagosServiceImpl service;
    private GestoPagoToken token;

    @BeforeEach
    void setUp() {
        service = new PagosServiceImpl(gestoPagoTokenService, gestoPagoTxClient,
                transaccionRepository, eventoTransaccionRepository,
                catalogoConsulta, bloqueoIdempotencia, historialPagosCache, 1, "DISP01", "083", 62);
        token = new GestoPagoToken();
        token.setToken("token-de-prueba");
        lenient().when(gestoPagoTokenService.obtenerTokenActivo(1, "DISP01"))
                .thenReturn(Optional.of(token));
    }

    private CatalogoProductoCache recarga() {
        CatalogoProductoCache p = new CatalogoProductoCache();
        p.setIdServicio(76);
        p.setIdProducto(205);
        p.setServicio("Telcel");
        p.setProducto("Recarga 100");
        p.setIdCatTipoServicio(2);
        p.setTipoFront((short) 1);
        p.setTipoReferencia("a");
        p.setPrecio(new BigDecimal("100.00"));
        return p;
    }

    private CatalogoProductoCache servicio() {
        CatalogoProductoCache p = new CatalogoProductoCache();
        p.setIdServicio(108);
        p.setIdProducto(272);
        p.setServicio("Agua");
        p.setProducto("Pago de recibo");
        p.setIdCatTipoServicio(3);
        p.setTipoFront((short) 2);
        p.setTipoReferencia("bc");
        return p;
    }

    private CatalogoProductoCache verificable() {
        CatalogoProductoCache p = new CatalogoProductoCache();
        p.setIdServicio(1125);
        p.setIdProducto(597);
        p.setServicio("Codigo promocional");
        p.setProducto("Codigo promocional");
        p.setIdCatTipoServicio(6);
        p.setTipoFront((short) 4);
        return p;
    }

    private VerificarReferenciaRequest request(Integer idServicio, Integer idProducto, String referencia) {
        VerificarReferenciaRequest r = new VerificarReferenciaRequest();
        r.setIdServicio(idServicio);
        r.setIdProducto(idProducto);
        r.setReferencia(referencia);
        return r;
    }

    private PagoRequestDto pago(CatalogoProductoCache producto, String referencia, BigDecimal monto) {
        PagoRequestDto r = new PagoRequestDto();
        r.setIdServicio(producto.getIdServicio());
        r.setIdProducto(producto.getIdProducto());
        r.setReferencia(referencia);
        r.setMonto(monto);
        r.setIdempotencyKey("clave-idem-123");
        return r;
    }

    @Test
    void verificarReferenciaValidaDevuelveSaldo() {
        when(catalogoConsulta.buscarActivo(1125, 597)).thenReturn(Optional.of(verificable()));
        when(gestoPagoTxClient.verifyReference(anyString(), any()))
                .thenReturn("""
                        <?xml version='1.0' encoding='UTF-8'?>
                        <RESPONSE>
                            <MENSAJE>
                                <CODIGO>01</CODIGO>
                                <TEXTO>Referencia Valida</TEXTO>
                                <SALDO>1034.5</SALDO>
                            </MENSAJE>
                        </RESPONSE>
                        """);

        VerificarReferenciaResponse respuesta = service.verificarReferencia(request(1125, 597, "GP0050OWE"));

        assertTrue(respuesta.getValida());
        assertEquals(0, respuesta.getCodigo());
        assertEquals("1034.5", respuesta.getMonto());
    }

    @Test
    void verificarReferenciaInvalidaDevuelveMensaje() {
        when(catalogoConsulta.buscarActivo(1125, 597)).thenReturn(Optional.of(verificable()));
        when(gestoPagoTxClient.verifyReference(anyString(), any()))
                .thenReturn("""
                        <?xml version='1.0' encoding='UTF-8'?>
                        <RESPONSE>
                            <MENSAJE>
                                <CODIGO>02</CODIGO>
                                <TEXTO>The code is not valid</TEXTO>
                            </MENSAJE>
                        </RESPONSE>
                        """);

        VerificarReferenciaResponse respuesta = service.verificarReferencia(request(1125, 597, "INVALIDO"));

        assertFalse(respuesta.getValida());
        assertTrue(respuesta.getMensaje().contains("not valid"));
    }

    @Test
    void verificarReferenciaDeProductoNoVerificableEsRechazada() {
        when(catalogoConsulta.buscarActivo(76, 205)).thenReturn(Optional.of(recarga()));
        VerificarReferenciaRequest req = request(76, 205, "5577777777");

        ApiException error = assertThrows(ApiException.class,
                () -> service.verificarReferencia(req));
        assertEquals("PAGO-002", error.getCode());
        verify(gestoPagoTxClient, never()).verifyReference(anyString(), any());
    }

    @Test
    void crearRecargaExitosaMarcaAprobada() {
        when(catalogoConsulta.buscarActivo(76, 205)).thenReturn(Optional.of(recarga()));
        when(transaccionRepository.findByUsuarioIdAndIdempotencyKey(1L, "clave-idem-123"))
                .thenReturn(Optional.empty());
        when(transaccionRepository.save(any(Transaccion.class))).thenAnswer(inv -> {
            Transaccion t = inv.getArgument(0);
            if (t.getId() == null) {
                t.setId(10L);
                t.setCreatedAt(Instant.now());
                t.setUpdatedAt(Instant.now());
            }
            return t;
        });
        when(gestoPagoTxClient.sendTx(anyString(), any())).thenReturn(XML_SENDTX_EXITO);

        TransaccionDto dto = service.crearTransaccion(1L, pago(recarga(), "5577777777", null));

        assertEquals("APROBADA", dto.getEstado());
        assertEquals("100048015", dto.getNumeroAutorizacion());
        assertEquals("1975170643", dto.getIdTx());
        assertEquals("701.99", dto.getMonto());
        assertEquals("6.0", dto.getComision());
        assertEquals("clave-idem-123", dto.getUpc());

        ArgumentCaptor<Map> captor = ArgumentCaptor.forClass(Map.class);
        verify(gestoPagoTxClient).sendTx(anyString(), captor.capture());
        Map<String, String> body = captor.getValue();
        assertEquals("76", body.get("idServicio"));
        assertEquals("205", body.get("idProducto"));
        assertEquals("5577777777", body.get("telefono"));
        assertEquals("clave-idem-123", body.get("upc"));
        assertEquals("083", body.get("unidad"));
        assertNotNull(body.get("horaLocal"));
        assertFalse(body.containsKey("montoPago"));
        assertFalse(body.containsKey("referencia"));
    }

    @Test
    void crearServicioEnviaReferenciaMontoYTelefonoFijo() {
        when(catalogoConsulta.buscarActivo(108, 272)).thenReturn(Optional.of(servicio()));
        when(transaccionRepository.findByUsuarioIdAndIdempotencyKey(1L, "clave-idem-123"))
                .thenReturn(Optional.empty());
        when(transaccionRepository.save(any(Transaccion.class))).thenAnswer(inv -> {
            Transaccion t = inv.getArgument(0);
            t.setId(11L);
            t.setCreatedAt(Instant.now());
            t.setUpdatedAt(Instant.now());
            return t;
        });
        when(gestoPagoTxClient.sendTx(anyString(), any())).thenReturn(XML_SENDTX_EXITO);

        service.crearTransaccion(1L, pago(servicio(), "5610440665", new BigDecimal("601.99")));

        ArgumentCaptor<Map> captor = ArgumentCaptor.forClass(Map.class);
        verify(gestoPagoTxClient).sendTx(anyString(), captor.capture());
        Map<String, String> body = captor.getValue();
        assertEquals("1111111111", body.get("telefono"));
        assertEquals("5610440665", body.get("referencia"));
        assertEquals("601.99", body.get("montoPago"));
    }

    @Test
    void crearTransaccionDuplicadaDevuelveLaExistenteSinLlamarAlProveedor() {
        when(catalogoConsulta.buscarActivo(76, 205)).thenReturn(Optional.of(recarga()));
        Transaccion existente = transaccion(76, 205, EstadoTransaccion.EN_PROCESO, "clave-otra");
        when(transaccionRepository.findByUsuarioIdAndIdempotencyKey(1L, "clave-idem-123"))
                .thenReturn(Optional.of(existente));

        TransaccionDto dto = service.crearTransaccion(1L, pago(recarga(), "5577777777", null));

        assertEquals("EN_PROCESO", dto.getEstado());
        verify(gestoPagoTxClient, never()).sendTx(anyString(), any());
        verify(transaccionRepository, never()).save(any());
    }

    @Test
    void crearReintentaTransaccionFallidaReutilizandoLaFila() {
        when(catalogoConsulta.buscarActivo(76, 205)).thenReturn(Optional.of(recarga()));
        Transaccion fallida = transaccion(76, 205, EstadoTransaccion.FALLIDA, "clave-idem-123");
        fallida.setErrorMensaje("Saldo insuficiente");
        fallida.setUpc("clave-idem-123");
        when(transaccionRepository.findByUsuarioIdAndIdempotencyKey(1L, "clave-idem-123"))
                .thenReturn(Optional.of(fallida));
        when(transaccionRepository.save(any(Transaccion.class))).thenAnswer(inv -> inv.getArgument(0));
        when(gestoPagoTxClient.sendTx(anyString(), any())).thenReturn(XML_SENDTX_EXITO);

        TransaccionDto dto = service.crearTransaccion(1L, pago(recarga(), "5577777777", null));

        assertEquals("APROBADA", dto.getEstado());
        assertEquals("clave-idem-123", dto.getUpc());
    }

    @Test
    void crearConProductoNoActivoEsRechazado() {
        when(catalogoConsulta.buscarActivo(999, 1)).thenReturn(Optional.empty());
        CatalogoProductoCache p = new CatalogoProductoCache();
        p.setIdServicio(999);
        p.setIdProducto(1);
        PagoRequestDto pagoReq = pago(p, "12345", new BigDecimal("50.00"));

        ApiException error = assertThrows(ApiException.class,
                () -> service.crearTransaccion(1L, pagoReq));
        assertEquals("PAGO-003", error.getCode());
    }

    @Test
    void crearServicioSinMontoEsRechazado() {
        when(catalogoConsulta.buscarActivo(108, 272)).thenReturn(Optional.of(servicio()));
        PagoRequestDto pagoReq = pago(servicio(), "5610440665", null);

        ApiException error = assertThrows(ApiException.class,
                () -> service.crearTransaccion(1L, pagoReq));
        assertEquals("PAGO-004", error.getCode());
    }

    @Test
    void crearConTimeoutDelProveedorQuedaEnProcesoParaConfirmar() {
        when(catalogoConsulta.buscarActivo(76, 205)).thenReturn(Optional.of(recarga()));
        when(transaccionRepository.findByUsuarioIdAndIdempotencyKey(1L, "clave-idem-123"))
                .thenReturn(Optional.empty());
        when(transaccionRepository.save(any(Transaccion.class))).thenAnswer(inv -> {
            Transaccion t = inv.getArgument(0);
            if (t.getId() == null) {
                t.setId(12L);
                t.setCreatedAt(Instant.now());
                t.setUpdatedAt(Instant.now());
            }
            return t;
        });
        when(gestoPagoTxClient.sendTx(anyString(), any()))
                .thenReturn("""
                        <?xml version='1.0' encoding='UTF-8'?>
                        <AUTORIZACION>
                            <NUM_AUTORIZACION>-1</NUM_AUTORIZACION>
                            <CODIGO_MENSAJE>82</CODIGO_MENSAJE>
                            <MENSAJE>Timeout alcanzado, transaccion no registrada</MENSAJE>
                        </AUTORIZACION>
                        """);

        TransaccionDto dto = service.crearTransaccion(1L, pago(recarga(), "5577777777", null));

        assertEquals("EN_PROCESO", dto.getEstado());
        assertTrue(dto.getErrorMensaje().contains("Timeout"));
    }

    @Test
    void crearConCarrierNoRespondeMarcaFallida() {
        when(catalogoConsulta.buscarActivo(76, 205)).thenReturn(Optional.of(recarga()));
        when(transaccionRepository.findByUsuarioIdAndIdempotencyKey(1L, "clave-idem-123"))
                .thenReturn(Optional.empty());
        when(transaccionRepository.save(any(Transaccion.class))).thenAnswer(inv -> {
            Transaccion t = inv.getArgument(0);
            t.setId(14L);
            t.setCreatedAt(Instant.now());
            t.setUpdatedAt(Instant.now());
            return t;
        });
        when(gestoPagoTxClient.sendTx(anyString(), any())).thenReturn(XML_SENDTX_CARRIER_DOWN);

        TransaccionDto dto = service.crearTransaccion(1L, pago(recarga(), "5577777777", null));

        assertEquals("FALLIDA", dto.getEstado());
        assertEquals("03", dto.getCodigoError());
        assertTrue(dto.getErrorMensaje().contains("carrier no responde"));
    }

    @Test
    void crearConRespuestaDuplicadaAplicadaSeRecuperaComoAprobada() {
        when(catalogoConsulta.buscarActivo(76, 205)).thenReturn(Optional.of(recarga()));
        when(transaccionRepository.findByUsuarioIdAndIdempotencyKey(1L, "clave-idem-123"))
                .thenReturn(Optional.empty());
        when(transaccionRepository.save(any(Transaccion.class))).thenAnswer(inv -> {
            Transaccion t = inv.getArgument(0);
            t.setId(13L);
            t.setCreatedAt(Instant.now());
            t.setUpdatedAt(Instant.now());
            return t;
        });
        when(gestoPagoTxClient.sendTx(anyString(), any()))
                .thenReturn("""
                        <?xml version='1.0' encoding='UTF-8'?>
                        <AUTORIZACION>
                            <NUM_AUTORIZACION>100057766</NUM_AUTORIZACION>
                            <CODIGO_MENSAJE>06</CODIGO_MENSAJE>
                            <MENSAJE>Upc ya fue registrado</MENSAJE>
                        </AUTORIZACION>
                        """);

        TransaccionDto dto = service.crearTransaccion(1L, pago(recarga(), "5577777777", null));

        assertEquals("APROBADA", dto.getEstado());
        assertEquals("100057766", dto.getNumeroAutorizacion());
    }

    @Test
    void confirmarAntesDe62SegundosNoLlamaAlProveedor() {
        Transaccion tx = transaccion(76, 205, EstadoTransaccion.EN_PROCESO, "clave-idem-123");
        tx.setId(20L);
        tx.setCreatedAt(Instant.now().minusSeconds(10));
        when(transaccionRepository.findByIdAndUsuarioId(20L, 1L)).thenReturn(Optional.of(tx));

        TransaccionDto dto = service.confirmarTransaccion(1L, 20L);

        assertEquals("EN_PROCESO", dto.getEstado());
        verify(gestoPagoTxClient, never()).confirmTx(anyString(), any());
    }

    @Test
    void confirmarExitosoMarcaAprobada() {
        CatalogoProductoCache p = recarga();
        when(catalogoConsulta.buscarActivo(76, 205)).thenReturn(Optional.of(p));
        Transaccion tx = transaccion(76, 205, EstadoTransaccion.EN_PROCESO, "clave-idem-123");
        tx.setId(21L);
        tx.setCreatedAt(Instant.now().minusSeconds(120));
        when(transaccionRepository.findByIdAndUsuarioId(21L, 1L)).thenReturn(Optional.of(tx));
        when(transaccionRepository.save(any(Transaccion.class))).thenAnswer(inv -> inv.getArgument(0));
        when(gestoPagoTxClient.confirmTx(anyString(), any())).thenReturn(XML_CONFIRM_EXITO);

        TransaccionDto dto = service.confirmarTransaccion(1L, 21L);

        assertEquals("APROBADA", dto.getEstado());
        assertEquals("100024988", dto.getNumeroAutorizacion());
        assertEquals("291437188", dto.getIdTx());
    }

    @Test
    void confirmarNoAplicadaMarcaFallida() {
        when(catalogoConsulta.buscarActivo(76, 205)).thenReturn(Optional.of(recarga()));
        Transaccion tx = transaccion(76, 205, EstadoTransaccion.EN_PROCESO, "clave-idem-123");
        tx.setId(22L);
        tx.setCreatedAt(Instant.now().minusSeconds(120));
        when(transaccionRepository.findByIdAndUsuarioId(22L, 1L)).thenReturn(Optional.of(tx));
        when(transaccionRepository.save(any(Transaccion.class))).thenAnswer(inv -> inv.getArgument(0));
        when(gestoPagoTxClient.confirmTx(anyString(), any())).thenReturn(XML_CONFIRM_NO_APLICADA);

        TransaccionDto dto = service.confirmarTransaccion(1L, 22L);

        assertEquals("FALLIDA", dto.getEstado());
        assertTrue(dto.getErrorMensaje().contains("no fue aplicada"));
    }

    @Test
    void confirmarDispositivoNoRegistradoMarcaFallida() {
        when(catalogoConsulta.buscarActivo(76, 205)).thenReturn(Optional.of(recarga()));
        Transaccion tx = transaccion(76, 205, EstadoTransaccion.EN_PROCESO, "clave-idem-123");
        tx.setId(24L);
        tx.setCreatedAt(Instant.now().minusSeconds(120));
        when(transaccionRepository.findByIdAndUsuarioId(24L, 1L)).thenReturn(Optional.of(tx));
        when(transaccionRepository.save(any(Transaccion.class))).thenAnswer(inv -> inv.getArgument(0));
        when(gestoPagoTxClient.confirmTx(anyString(), any()))
                .thenReturn(XML_CONFIRM_DISPOSITIVO_NO_REGISTRADO);

        TransaccionDto dto = service.confirmarTransaccion(1L, 24L);

        assertEquals("FALLIDA", dto.getEstado());
        assertEquals("51", dto.getCodigoError());
        assertEquals("Dispositivo no registrado", dto.getErrorMensaje());
    }

    @Test
    void confirmarDeTransaccionInexistenteEsRechazada() {
        when(transaccionRepository.findByIdAndUsuarioId(99L, 1L)).thenReturn(Optional.empty());

        ApiException error = assertThrows(ApiException.class,
                () -> service.confirmarTransaccion(1L, 99L));
        assertEquals("PAGO-005", error.getCode());
    }

    @Test
    void confirmarTransaccionYaFinalizadaNoLlamaraAlProveedor() {
        Transaccion tx = transaccion(76, 205, EstadoTransaccion.FALLIDA, "clave-idem-123");
        tx.setId(23L);
        when(transaccionRepository.findByIdAndUsuarioId(23L, 1L)).thenReturn(Optional.of(tx));

        TransaccionDto dto = service.confirmarTransaccion(1L, 23L);

        assertEquals("FALLIDA", dto.getEstado());
        verify(gestoPagoTxClient, never()).confirmTx(anyString(), any());
    }

    @Test
    void historialOrdenaMasRecientesPrimero() {
        Transaccion a = transaccion(76, 205, EstadoTransaccion.APROBADA, "k1");
        a.setId(1L);
        Transaccion b = transaccion(108, 272, EstadoTransaccion.PENDIENTE, "k2");
        b.setId(2L);
        when(transaccionRepository.findByUsuarioIdOrderByCreatedAtDesc(1L)).thenReturn(List.of(b, a));
        when(historialPagosCache.obtener(1L)).thenReturn(Optional.empty());

        List<TransaccionDto> historial = service.historial(1L);

        assertEquals(2, historial.size());
        assertEquals("PENDIENTE", historial.get(0).getEstado());
        assertEquals("APROBADA", historial.get(1).getEstado());
    }

    @Test
    void historialSeSirveDeRedisSinTocarPostgres() {
        TransaccionDto enCache = new TransaccionDto();
        enCache.setId(9L);
        enCache.setEstado("APROBADA");
        when(historialPagosCache.obtener(1L)).thenReturn(Optional.of(List.of(enCache)));

        List<TransaccionDto> historial = service.historial(1L);

        assertEquals(1, historial.size());
        assertEquals(9L, historial.get(0).getId());
        verify(transaccionRepository, never()).findByUsuarioIdOrderByCreatedAtDesc(anyLong());
    }

    @Test
    void historialEnCacheMissConsultaPostgresYLLenaElCache() {
        Transaccion a = transaccion(76, 205, EstadoTransaccion.APROBADA, "k1");
        a.setId(1L);
        when(historialPagosCache.obtener(1L)).thenReturn(Optional.empty());
        when(transaccionRepository.findByUsuarioIdOrderByCreatedAtDesc(1L)).thenReturn(List.of(a));

        service.historial(1L);

        verify(historialPagosCache).guardar(eq(1L), anyList());
    }

    @Test
    void unPagoAprobadoQuedaEnElHistorialDeRedis() {
        when(catalogoConsulta.buscarActivo(76, 205)).thenReturn(Optional.of(recarga()));
        when(transaccionRepository.findByUsuarioIdAndIdempotencyKey(anyLong(), anyString()))
                .thenReturn(Optional.empty());
        when(transaccionRepository.save(any(Transaccion.class))).thenAnswer(inv -> {
            Transaccion tx = inv.getArgument(0);
            if (tx.getId() == null) {
                tx.setId(42L);
            }
            return tx;
        });
        when(gestoPagoTxClient.sendTx(anyString(), any())).thenReturn(XML_SENDTX_EXITO);

        TransaccionDto dto = service.crearTransaccion(1L, pago(recarga(), "5577777777", new BigDecimal("100.00")));

        assertEquals("APROBADA", dto.getEstado());
        verify(historialPagosCache).registrar(eq(1L), argThat(t -> t.getId() != null
                && t.getId() == 42L && "APROBADA".equals(t.getEstado())));
    }

    @Test
    void siRedisEstaCaidoElHistorialSeSigueSirviendoDesdePostgres() {
        Transaccion a = transaccion(76, 205, EstadoTransaccion.APROBADA, "k1");
        a.setId(1L);
        when(historialPagosCache.obtener(1L)).thenReturn(Optional.empty());
        when(transaccionRepository.findByUsuarioIdOrderByCreatedAtDesc(1L)).thenReturn(List.of(a));
        lenient().doThrow(new RuntimeException("redis caido"))
                .when(historialPagosCache).guardar(anyLong(), anyList());

        List<TransaccionDto> historial = service.historial(1L);

        assertEquals(1, historial.size());
        assertEquals(1L, historial.get(0).getId());
    }

    @Test
    void siRedisEstaCaidoAlRegistrarElPagoEsteNoSePierde() {
        when(catalogoConsulta.buscarActivo(76, 205)).thenReturn(Optional.of(recarga()));
        when(transaccionRepository.findByUsuarioIdAndIdempotencyKey(anyLong(), anyString()))
                .thenReturn(Optional.empty());
        when(transaccionRepository.save(any(Transaccion.class))).thenAnswer(inv -> {
            Transaccion tx = inv.getArgument(0);
            if (tx.getId() == null) {
                tx.setId(42L);
            }
            return tx;
        });
        when(gestoPagoTxClient.sendTx(anyString(), any())).thenReturn(XML_SENDTX_EXITO);
        lenient().doThrow(new RuntimeException("redis caido"))
                .when(historialPagosCache).registrar(anyLong(), any());

        TransaccionDto dto = service.crearTransaccion(1L, pago(recarga(), "5577777777", new BigDecimal("100.00")));

        assertEquals("APROBADA", dto.getEstado());
    }

    @Test
    void pendientesDevuelveSoloEstadosPendientesYOrdenados() {
        Transaccion a = transaccion(76, 205, EstadoTransaccion.EN_PROCESO, "k1");
        a.setId(101L);
        Transaccion b = transaccion(108, 272, EstadoTransaccion.FALLIDA, "k2");
        b.setId(102L);

        when(transaccionRepository.findByUsuarioIdAndEstadoInOrderByCreatedAtDesc(
                eq(1L), argThat(estados -> estados != null && estados.size() == 3
                        && estados.contains(EstadoTransaccion.PENDIENTE)
                        && estados.contains(EstadoTransaccion.EN_PROCESO)
                        && estados.contains(EstadoTransaccion.FALLIDA))))
                .thenReturn(List.of(a, b));

        List<PagoPendienteDto> pendientes = service.pendientes(1L);

        assertEquals(2, pendientes.size());
        assertEquals(101L, pendientes.get(0).getId());
        assertEquals("EN_PROCESO", pendientes.get(0).getEstado());
        assertTrue(pendientes.get(0).getPuedeConfirmar());
        assertFalse(pendientes.get(0).getPuedeReintentar());

        assertEquals(102L, pendientes.get(1).getId());
        assertEquals("FALLIDA", pendientes.get(1).getEstado());
        assertFalse(pendientes.get(1).getPuedeConfirmar());
        assertTrue(pendientes.get(1).getPuedeReintentar());
    }

    @Test
    void pagarServicioEjecutaFlujoFirmarObtenerTokenYEnviarSendTx() {
        when(catalogoConsulta.buscarActivo(108, 272)).thenReturn(Optional.of(servicio()));
        when(gestoPagoTxClient.sendTx(eq("Bearer token-de-prueba"), any())).thenReturn(XML_SENDTX_EXITO);

        PagarServicioRequestDto req = PagarServicioRequestDto.builder()
                .idServicio(108)
                .idProducto(272)
                .referencia("25720381")
                .montoPago(new BigDecimal("701.99"))
                .build();

        PagarServicioResponseDto res = service.pagarServicio(null, req);

        assertEquals("APROBADA", res.getEstado());
        assertEquals(108, res.getIdServicio());
        assertEquals(272, res.getIdProducto());
        assertEquals("25720381", res.getReferencia());
        assertNotNull(res.getHoraLocal());
        assertEquals(14, res.getHoraLocal().length());
        assertNotNull(res.getUpc());
        assertEquals(15, res.getUpc().length());
        assertNotNull(res.getFirma());
        assertEquals("100048015", res.getNumAutorizacion());
        assertEquals("1975170643", res.getIdTx());

        FirmaServiceImpl firmaService = new FirmaServiceImpl("gestopago-secret");
        Firma desencriptada = firmaService.desencriptar(res.getFirma());
        assertEquals(108, desencriptada.getIdServicio());
        assertEquals(272, desencriptada.getIdProducto());
        assertEquals("25720381", desencriptada.getReferencia());
        assertEquals(res.getHoraLocal(), desencriptada.getHoraLocal());
        assertEquals("701.99", desencriptada.getMontoPago());
        assertEquals(res.getUpc(), desencriptada.getUpc());
    }

    @Test
    void pagarServicioRenuevaTokenSiNoExisteEnBaseDeDatos() {
        when(gestoPagoTokenService.obtenerTokenActivo(1, "DISP01"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(token));
        when(catalogoConsulta.buscarActivo(108, 272)).thenReturn(Optional.of(servicio()));
        when(gestoPagoTxClient.sendTx(eq("Bearer token-de-prueba"), any())).thenReturn(XML_SENDTX_EXITO);

        PagarServicioRequestDto req = PagarServicioRequestDto.builder()
                .idServicio(108)
                .idProducto(272)
                .telefono("25720381")
                .montoPago(new BigDecimal("701.99"))
                .build();

        PagarServicioResponseDto res = service.pagarServicio(null, req);

        verify(gestoPagoTokenService, times(1)).renovarToken();
        assertEquals("APROBADA", res.getEstado());
    }

    @Test
    void crearRecargaConMontoManipuladoEsRechazada() {
        when(catalogoConsulta.buscarActivo(76, 205)).thenReturn(Optional.of(recarga()));
        PagoRequestDto req = pago(recarga(), "5577777777", new BigDecimal("10.00"));

        ApiException error = assertThrows(ApiException.class,
                () -> service.crearTransaccion(1L, req));

        assertEquals("PAGO-004", error.getCode());
        verify(gestoPagoTxClient, never()).sendTx(anyString(), any());
    }

    @Test
    void pagarServicioConProductoNoExistenteEnCatalogoEsRechazado() {
        when(catalogoConsulta.buscarActivo(999, 888)).thenReturn(Optional.empty());
        PagarServicioRequestDto req = PagarServicioRequestDto.builder()
                .idServicio(999)
                .idProducto(888)
                .referencia("25720381")
                .montoPago(new BigDecimal("100.00"))
                .build();

        ApiException error = assertThrows(ApiException.class,
                () -> service.pagarServicio(null, req));

        assertEquals("PAGO-003", error.getCode());
        verify(gestoPagoTxClient, never()).sendTx(anyString(), any());
    }

    @Test
    void pagarServicioConMontoManipuladoEsRechazado() {
        when(catalogoConsulta.buscarActivo(76, 205)).thenReturn(Optional.of(recarga()));
        PagarServicioRequestDto req = PagarServicioRequestDto.builder()
                .idServicio(76)
                .idProducto(205)
                .telefono("5577777777")
                .montoPago(new BigDecimal("5.00"))
                .build();

        ApiException error = assertThrows(ApiException.class,
                () -> service.pagarServicio(null, req));

        assertEquals("PAGO-004", error.getCode());
        verify(gestoPagoTxClient, never()).sendTx(anyString(), any());
    }

    @Test
    void pagarServicioDuplicadoPorUpcDevuelveExistenteSinLlamarAlProveedor() {
        when(catalogoConsulta.buscarActivo(108, 272)).thenReturn(Optional.of(servicio()));
        Transaccion existente = transaccion(108, 272, EstadoTransaccion.APROBADA, "upc-dup-123");
        existente.setId(55L);
        existente.setUpc("upc-dup-123");
        existente.setIdTx("1975170643");
        existente.setNumeroAutorizacion("100048015");
        when(transaccionRepository.findFirstByUpcOrderByCreatedAtDesc("upc-dup-123"))
                .thenReturn(Optional.of(existente));

        PagarServicioRequestDto req = PagarServicioRequestDto.builder()
                .idServicio(108)
                .idProducto(272)
                .referencia("25720381")
                .montoPago(new BigDecimal("701.99"))
                .upc("upc-dup-123")
                .build();

        PagarServicioResponseDto res = service.pagarServicio(null, req);

        assertEquals("APROBADA", res.getEstado());
        assertEquals(55L, res.getIdTransaccion());
        assertEquals("100048015", res.getNumAutorizacion());
        verify(gestoPagoTxClient, never()).sendTx(anyString(), any());
    }

    @Test
    void confirmarServicioConciliaOperacionEnProcesoContraProveedor() {
        when(catalogoConsulta.buscarActivo(108, 272)).thenReturn(Optional.of(servicio()));
        when(transaccionRepository.findFirstByUpcOrderByCreatedAtDesc("upc-conciliar"))
                .thenReturn(Optional.empty());
        when(gestoPagoTxClient.confirmTx(eq("Bearer token-de-prueba"), any())).thenReturn(XML_CONFIRM_EXITO);

        PagarServicioRequestDto req = PagarServicioRequestDto.builder()
                .idServicio(108)
                .idProducto(272)
                .referencia("25720381")
                .montoPago(new BigDecimal("701.99"))
                .upc("upc-conciliar")
                .build();

        PagarServicioResponseDto res = service.confirmarServicio(null, req);

        assertEquals("APROBADA", res.getEstado());
        assertEquals("100024988", res.getNumAutorizacion());
        assertEquals("291437188", res.getIdTx());
    }

    @Test
    void crearConValidacionFallidaRegistraIntentoFallido() {
        when(catalogoConsulta.buscarActivo(999, 1)).thenReturn(Optional.empty());
        CatalogoProductoCache p = new CatalogoProductoCache();
        p.setIdServicio(999);
        p.setIdProducto(1);
        PagoRequestDto pagoReq = pago(p, "12345", new BigDecimal("50.00"));

        ApiException error = assertThrows(ApiException.class,
                () -> service.crearTransaccion(1L, pagoReq));
        assertEquals("PAGO-003", error.getCode());

        ArgumentCaptor<Transaccion> captor = ArgumentCaptor.forClass(Transaccion.class);
        verify(transaccionRepository).save(captor.capture());
        Transaccion guardada = captor.getValue();
        assertEquals(1L, guardada.getUsuarioId());
        assertEquals(999, guardada.getIdServicio());
        assertEquals(1, guardada.getIdProducto());
        assertEquals("12345", guardada.getReferencia());
        assertEquals(new BigDecimal("50.00"), guardada.getMonto());
        assertEquals(EstadoTransaccion.FALLIDA, guardada.getEstado());
        assertEquals("PAGO-003", guardada.getCodigoError());
        assertNotNull(guardada.getErrorMensaje());
    }

    @Test
    void pagarServicioRechazadoReflejaCodigoYMensajeGestoPago() {
        when(catalogoConsulta.buscarActivo(76, 205)).thenReturn(Optional.of(recarga()));
        when(gestoPagoTxClient.sendTx(eq("Bearer token-de-prueba"), any()))
                .thenReturn(XML_SENDTX_CARRIER_DOWN);

        PagarServicioRequestDto req = PagarServicioRequestDto.builder()
                .idServicio(76)
                .idProducto(205)
                .telefono("5577777777")
                .montoPago(new BigDecimal("100.00"))
                .build();

        PagarServicioResponseDto res = service.pagarServicio(null, req);

        assertEquals("FALLIDA", res.getEstado());
        assertEquals("03", res.getCodigoMensaje());
        assertTrue(res.getMensaje().contains("carrier no responde"));
    }

    @Test
    void crearCompraFallidaEnviaNumeroAutorizacionMenosUnoAlCorreo(@Mock EmailService emailService,
                                                                 @Mock UsuarioRepository usuarioRepository) {
        ReflectionTestUtils.setField(service, "emailService", emailService);
        ReflectionTestUtils.setField(service, "usuarioRepository", usuarioRepository);
        Usuario usuario = new Usuario();
        usuario.setId(1L);
        usuario.setEmail("cliente@test.com");
        usuario.setNombre("Cliente Prueba");
        when(usuarioRepository.findById(1L)).thenReturn(Optional.of(usuario));
        when(catalogoConsulta.buscarActivo(76, 205)).thenReturn(Optional.of(recarga()));
        when(transaccionRepository.findByUsuarioIdAndIdempotencyKey(1L, "clave-idem-123"))
                .thenReturn(Optional.empty());
        when(transaccionRepository.save(any(Transaccion.class))).thenAnswer(inv -> {
            Transaccion t = inv.getArgument(0);
            if (t.getId() == null) {
                t.setId(99L);
                t.setCreatedAt(Instant.now());
                t.setUpdatedAt(Instant.now());
            }
            return t;
        });
        when(gestoPagoTxClient.sendTx(anyString(), any())).thenReturn(XML_SENDTX_CARRIER_DOWN);

        TransaccionDto dto = service.crearTransaccion(1L, pago(recarga(), "5577777777", null));

        assertEquals("FALLIDA", dto.getEstado());
        verify(emailService).enviarNotificacionMovimiento(
                eq("cliente@test.com"),
                eq("Cliente Prueba"),
                eq("Telcel - Recarga 100"),
                eq("5577777777"),
                eq("$100.00 MXN"),
                eq("clave-idem-123"),
                eq("-1"),
                eq("FALLIDA"),
                anyString(),
                any()
        );
    }

    @Test
    void pagarServicioFallidoEnviaNumeroAutorizacionMenosUnoAlCorreo(@Mock EmailService emailService,
                                                                   @Mock UsuarioRepository usuarioRepository) {
        ReflectionTestUtils.setField(service, "emailService", emailService);
        ReflectionTestUtils.setField(service, "usuarioRepository", usuarioRepository);
        Usuario usuario = new Usuario();
        usuario.setId(1L);
        usuario.setEmail("cliente@test.com");
        usuario.setNombre("Cliente Prueba");
        when(usuarioRepository.findById(1L)).thenReturn(Optional.of(usuario));
        when(catalogoConsulta.buscarActivo(76, 205)).thenReturn(Optional.of(recarga()));
        when(transaccionRepository.findByUsuarioIdAndIdempotencyKey(eq(1L), anyString()))
                .thenReturn(Optional.empty());
        when(transaccionRepository.save(any(Transaccion.class))).thenAnswer(inv -> {
            Transaccion t = inv.getArgument(0);
            if (t.getId() == null) {
                t.setId(100L);
                t.setCreatedAt(Instant.now());
                t.setUpdatedAt(Instant.now());
            }
            return t;
        });
        when(gestoPagoTxClient.sendTx(eq("Bearer token-de-prueba"), any()))
                .thenReturn(XML_CONFIRM_NO_APLICADA);

        PagarServicioRequestDto req = PagarServicioRequestDto.builder()
                .idServicio(76)
                .idProducto(205)
                .telefono("5577777777")
                .montoPago(new BigDecimal("100.00"))
                .build();

        PagarServicioResponseDto res = service.pagarServicio(1L, req);

        assertEquals("FALLIDA", res.getEstado());
        verify(emailService).enviarNotificacionMovimiento(
                eq("cliente@test.com"),
                eq("Cliente Prueba"),
                eq("Telcel - Recarga 100"),
                eq("5577777777"),
                eq("$100.00 MXN"),
                anyString(),
                eq("-1"),
                eq("FALLIDA"),
                anyString(),
                any()
        );
    }

    private Transaccion transaccion(Integer idServicio, Integer idProducto,
                                    EstadoTransaccion estado, String clave) {
        Transaccion tx = new Transaccion();
        tx.setUsuarioId(1L);
        tx.setIdServicio(idServicio);
        tx.setIdProducto(idProducto);
        tx.setServicio("Servicio");
        tx.setProducto("Producto");
        tx.setReferencia("5577777777");
        tx.setMonto(new BigDecimal("100.00"));
        tx.setComision(BigDecimal.ZERO);
        tx.setEstado(estado);
        tx.setIdempotencyKey(clave);
        tx.setUpc("clave-idem-123");
        tx.setUnidad("083");
        tx.setCreatedAt(Instant.now().minusSeconds(300));
        tx.setUpdatedAt(Instant.now().minusSeconds(300));
        return tx;
    }
}