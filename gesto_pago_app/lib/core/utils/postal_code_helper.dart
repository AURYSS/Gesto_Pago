import 'package:dio/dio.dart';

class PostalCodeResult {
  const PostalCodeResult({
    required this.found,
    required this.estado,
    required this.municipio,
    this.colonias = const [],
  });

  final bool found;
  final String estado;
  final String municipio;
  final List<String> colonias;
}

class PostalCodeHelper {
  PostalCodeHelper._();

  static final Map<String, PostalCodeResult> _cache = {};

  static final Dio _http = Dio(
    BaseOptions(
      connectTimeout: const Duration(milliseconds: 4500),
      receiveTimeout: const Duration(milliseconds: 4500),
      headers: const {'Accept': 'application/json'},
    ),
  );

  static const List<(int, int, String)> _cpStateRanges = [
    (1000, 16999, 'Ciudad de México'),
    (20000, 20999, 'Aguascalientes'),
    (21000, 22999, 'Baja California'),
    (23000, 23999, 'Baja California Sur'),
    (24000, 24999, 'Campeche'),
    (25000, 27999, 'Coahuila de Zaragoza'),
    (28000, 28999, 'Colima'),
    (29000, 30999, 'Chiapas'),
    (31000, 33999, 'Chihuahua'),
    (34000, 35999, 'Durango'),
    (36000, 38999, 'Guanajuato'),
    (39000, 41999, 'Guerrero'),
    (42000, 43999, 'Hidalgo'),
    (44000, 49999, 'Jalisco'),
    (50000, 57999, 'Estado de México'),
    (58000, 61999, 'Michoacán de Ocampo'),
    (62000, 62999, 'Morelos'),
    (63000, 63999, 'Nayarit'),
    (64000, 67999, 'Nuevo León'),
    (68000, 71999, 'Oaxaca'),
    (72000, 75999, 'Puebla'),
    (76000, 76999, 'Querétaro'),
    (77000, 77999, 'Quintana Roo'),
    (78000, 79999, 'San Luis Potosí'),
    (80000, 82999, 'Sinaloa'),
    (83000, 85999, 'Sonora'),
    (86000, 86999, 'Tabasco'),
    (87000, 89999, 'Tamaulipas'),
    (90000, 90999, 'Tlaxcala'),
    (91000, 96999, 'Veracruz de Ignacio de la Llave'),
    (97000, 97999, 'Yucatán'),
    (98000, 99999, 'Zacatecas'),
  ];

  static String _inferStateFromPrefix(String cp) {
    final num = int.tryParse(cp);
    if (num == null) return '';
    for (final (min, max, state) in _cpStateRanges) {
      if (num >= min && num <= max) return state;
    }
    return '';
  }

  /// Consulta Estado, Municipio y Colonias a partir de un C.P. mexicano de 5 dígitos.
  static Future<PostalCodeResult> lookup(String rawCp) async {
    final cp = rawCp.replaceAll(RegExp(r'\D'), '');
    if (!RegExp(r'^\d{5}$').hasMatch(cp)) {
      return const PostalCodeResult(found: false, estado: '', municipio: '');
    }

    final cached = _cache[cp];
    if (cached != null) return cached;

    // 1. Fuente principal: Postali (SEPOMEX oficial)
    try {
      final res = await _http.get<dynamic>('https://postali.app/api/v1/mx/cp/$cp');
      final data = res.data;
      if (data is Map) {
        final estado = (data['estado'] as String? ?? '').trim();
        final municipio = (data['municipio'] as String? ?? '').trim();
        final asentamientos = data['asentamientos'];
        final colonias = <String>{};
        if (asentamientos is List) {
          for (final item in asentamientos) {
            if (item is Map) {
              final nombre = (item['nombre'] as String? ?? '').trim();
              if (nombre.isNotEmpty) colonias.add(nombre);
            }
          }
        }
        if (estado.isNotEmpty || municipio.isNotEmpty) {
          final result = PostalCodeResult(
            found: true,
            estado: estado,
            municipio: municipio,
            colonias: colonias.toList(),
          );
          _cache[cp] = result;
          return result;
        }
      }
    } catch (_) {
      // Continuar al respaldo
    }

    // 2. Respaldo: Zippopotam + Nominatim
    var estado = '';
    var municipio = '';
    final colonias = <String>{};

    try {
      final results = await Future.wait([
        _http.get<dynamic>('https://api.zippopotam.us/mx/$cp').catchError((_) => Response(requestOptions: RequestOptions())),
        _http
            .get<dynamic>(
              'https://nominatim.openstreetmap.org/search',
              queryParameters: {
                'postalcode': cp,
                'country': 'Mexico',
                'format': 'json',
                'addressdetails': 1,
                'limit': 1,
              },
              options: Options(headers: {'User-Agent': 'GestoPagoMobile/1.0'}),
            )
            .catchError((_) => Response(requestOptions: RequestOptions())),
      ]);

      final zipData = results[0].data;
      if (zipData is Map && zipData['places'] is List) {
        final places = zipData['places'] as List;
        if (places.isNotEmpty && places[0] is Map) {
          estado = ((places[0] as Map)['state'] as String? ?? '').trim();
          for (final p in places) {
            if (p is Map) {
              final name = (p['place name'] as String? ?? '').trim();
              if (name.isNotEmpty) colonias.add(name);
            }
          }
        }
      }

      final nomData = results[1].data;
      if (nomData is List && nomData.isNotEmpty && nomData[0] is Map) {
        final addr = (nomData[0] as Map)['address'];
        if (addr is Map) {
          if (estado.isEmpty) {
            estado = (addr['state'] as String? ?? '').trim();
          }
          municipio = ((addr['county'] ?? addr['borough'] ?? addr['city'] ?? addr['town']) as String? ?? '').trim();
        }
      }
    } catch (_) {
      // Ignorar error de red
    }

    if (estado.isEmpty) {
      estado = _inferStateFromPrefix(cp);
    }

    final found = estado.isNotEmpty && municipio.isNotEmpty;
    final result = PostalCodeResult(
      found: found,
      estado: estado,
      municipio: municipio,
      colonias: colonias.toList(),
    );
    if (found) {
      _cache[cp] = result;
    }
    return result;
  }
}
