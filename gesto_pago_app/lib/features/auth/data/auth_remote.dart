import 'package:dio/dio.dart';

import '../../../core/config/app_config.dart';
import '../../../core/network/api_client.dart';
import '../../../core/network/app_exception.dart';
import '../../auth/domain/auth_session.dart';
import '../domain/persona_fisica_registro.dart';

class LoginResponse {
  const LoginResponse({
    required this.accessToken,
    required this.refreshToken,
    required this.tokenType,
    required this.expiresIn,
    required this.nombre,
    required this.roles,
  });

  factory LoginResponse.fromJson(Map<String, dynamic> json) {
    final accessToken = json['accessToken'];
    final refreshToken = json['refreshToken'];
    final nombre = json['nombre'] ?? '';
    if (accessToken is! String || refreshToken is! String) {
      throw const SerializationException('Respuesta de login inválida.');
    }
    return LoginResponse(
      accessToken: accessToken,
      refreshToken: refreshToken,
      tokenType: json['tokenType'] as String? ?? 'Bearer',
      expiresIn: (json['expiresIn'] as num?)?.toInt() ?? 0,
      nombre: nombre is String ? nombre : '',
      roles: (json['roles'] as List?)?.whereType<String>().toList() ?? const [],
    );
  }

  final String accessToken;
  final String refreshToken;
  final String tokenType;
  final int expiresIn;
  final String nombre;
  final List<String> roles;

  AuthSession toSession(String email) => AuthSession(
        email: email,
        nombre: nombre,
        accessToken: accessToken,
        refreshToken: refreshToken,
        roles: roles,
      );
}

/// Llamadas HTTP de autenticación contra el backend de la aplicación.
class AuthRemote {
  AuthRemote(this._dio);

  final Dio _dio;

  Future<LoginResult> login({
    required String email,
    required String password,
  }) async {
    try {
      final response = await _dio.post(
        '/auth/login',
        data: {
          'email': email.trim().toLowerCase(),
          'password': password,
          'dispositivo': 'MOVIL',
        },
      );
      final json = _mapJson(response.data, 'login');
      if (json['requiere2Fa'] == true) {
        return LoginResult(
          requiere2Fa: true,
          tempToken: json['tempToken'] as String?,
          codigo2FaDev: json['codigo2FaDev'] as String?,
          correoEnmascarado: json['correoEnmascarado'] as String?,
          dispositivo: json['dispositivo'] as String? ?? 'MOVIL',
        );
      }
      final loginResponse = LoginResponse.fromJson(json);
      return LoginResult(
        requiere2Fa: false,
        session: loginResponse.toSession(email.trim().toLowerCase()),
      );
    } catch (e) {
      throw ApiClient.unwrap(e);
    }
  }

  Future<LoginResponse> verify2Fa({
    required String tempToken,
    required String codigo,
    bool forzarCierre = false,
  }) async {
    try {
      final response = await _dio.post(
        '/auth/2fa/verify',
        data: {
          'tempToken': tempToken,
          'codigo': codigo.trim(),
          'forzarCierre': forzarCierre,
        },
      );
      return LoginResponse.fromJson(_mapJson(response.data, 'verificación 2FA'));
    } catch (e) {
      throw ApiClient.unwrap(e);
    }
  }

  Future<LoginResponse> register({
    required String nombre,
    required String email,
    required String password,
  }) async {
    try {
      final response = await _dio.post(
        '/auth/register',
        data: {'nombre': nombre, 'email': email.trim().toLowerCase(), 'password': password},
      );
      return LoginResponse.fromJson(_mapJson(response.data, 'registro'));
    } catch (e) {
      throw ApiClient.unwrap(e);
    }
  }

  Future<({bool existe, bool checked})> checkEmailExists(String email) async {
    final normalized = email.trim().toLowerCase();
    if (normalized.isEmpty) return (existe: false, checked: false);

    final microDio = Dio(
      BaseOptions(
        baseUrl: AppConfig.microUsuariosBaseUrl,
        connectTimeout: const Duration(seconds: 3),
        receiveTimeout: const Duration(seconds: 3),
        headers: {'Accept': 'application/json'},
      ),
    );

    final results = await Future.wait([
      _dio
          .get<dynamic>(
            '/auth/existe-correo',
            queryParameters: {'email': normalized},
            options: Options(
              sendTimeout: const Duration(seconds: 4),
              receiveTimeout: const Duration(seconds: 4),
            ),
          )
          .then((r) {
            if (r.statusCode != null && r.statusCode! >= 200 && r.statusCode! < 300 && r.data is Map) {
              return (existe: r.data['existe'] == true, checked: true);
            }
            return (existe: false, checked: false);
          })
          .catchError((_) => (existe: false, checked: false)),
      microDio
          .get<dynamic>(
            '/api/clientes/existe-correo',
            queryParameters: {'correo': normalized},
          )
          .then((r) {
            if (r.statusCode != null && r.statusCode! >= 200 && r.statusCode! < 300 && r.data is Map) {
              return (existe: r.data['existe'] == true, checked: true);
            }
            return (existe: false, checked: false);
          })
          .catchError((_) => (existe: false, checked: false)),
    ]);

    final existe = results.any((r) => r.existe);
    final checked = results.any((r) => r.checked);
    return (existe: existe, checked: checked);
  }

  Future<LoginResponse> registerPersonaFisica(PersonaFisicaRegistro datos) async {
    // 1. Intentar registrar en micro-usuarios (/api/clientes)
    try {
      final microDio = Dio(
        BaseOptions(
          baseUrl: AppConfig.microUsuariosBaseUrl,
          connectTimeout: const Duration(seconds: 5),
          receiveTimeout: const Duration(seconds: 15),
          headers: {'Content-Type': 'application/json', 'Accept': 'application/json'},
        ),
      );
      await microDio.post(
        '/api/clientes',
        data: datos.toMicroUsuariosPayload(),
      );
    } on DioException catch (e) {
      final status = e.response?.statusCode;
      if (e.type == DioExceptionType.badResponse && (status == 400 || status == 409 || status == 422)) {
        final data = e.response?.data;
        var msg = 'Error de validación en el registro.';
        if (data is Map) {
          final raw = data['mensaje'] ?? data['message'] ?? data['error'];
          if (raw is String && raw.trim().isNotEmpty) {
            msg = raw.trim();
          }
        }
        throw ApiException(msg, statusCode: status);
      }
      // Ignorar fallo de red si micro-usuarios no está levantado en puerto 8081
    } catch (_) {
      // Ignorar fallo si micro-usuarios no está levantado en puerto 8081
    }

    // 2. Registrar en api-gesto-pago (/auth/register) para autenticación unificada
    return register(
      nombre: datos.nombreCompleto,
      email: datos.correo,
      password: datos.password,
    );
  }

  Future<LoginResponse> refresh({required String refreshToken}) async {
    try {
      final response = await _dio.post(
        '/auth/refresh',
        data: {'refreshToken': refreshToken},
      );
      return LoginResponse.fromJson(_mapJson(response.data, 'refresh'));
    } catch (e) {
      throw ApiClient.unwrap(e);
    }
  }

  /// Convierte el body a mapa de autenticación. Si el servidor respondió con
  /// algo que no es un JSON objeto (HTML, texto, error de proxy/CORS), se
  /// lanza una [SerializationException] tipada en lugar de un TypeError crudo.
  static Map<String, dynamic> _mapJson(Object? data, String accion) {
    if (data is Map<String, dynamic>) {
      return data;
    }
    throw SerializationException('Respuesta de $accion inválida.');
  }

  Future<void> logout({required String refreshToken}) async {
    await _dio.post<void>(
      '/auth/logout',
      options: Options(headers: {'Authorization': 'Refresh $refreshToken'}),
    );
  }

  Future<bool> validateSession() async {
    try {
      final response = await _dio.get('/auth/validar-sesion');
      final json = response.data;
      if (json is Map && json['valido'] == true) {
        return true;
      }
      return false;
    } catch (e) {
      throw ApiClient.unwrap(e);
    }
  }
}