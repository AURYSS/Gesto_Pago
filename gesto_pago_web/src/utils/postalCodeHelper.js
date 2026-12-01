// Utilidad para consultar Estado, Municipio y Colonias a partir de un Código Postal mexicano (5 dígitos)

const cpCache = new Map();

// Mapa de rangos oficiales de C.P. a Estado como respaldo en caso de falta de conexión
const CP_STATE_RANGES = [
  [1000, 16999, 'Ciudad de México'],
  [20000, 20999, 'Aguascalientes'],
  [21000, 22999, 'Baja California'],
  [23000, 23999, 'Baja California Sur'],
  [24000, 24999, 'Campeche'],
  [25000, 27999, 'Coahuila de Zaragoza'],
  [28000, 28999, 'Colima'],
  [29000, 30999, 'Chiapas'],
  [31000, 33999, 'Chihuahua'],
  [34000, 35999, 'Durango'],
  [36000, 38999, 'Guanajuato'],
  [39000, 41999, 'Guerrero'],
  [42000, 43999, 'Hidalgo'],
  [44000, 49999, 'Jalisco'],
  [50000, 57999, 'Estado de México'],
  [58000, 61999, 'Michoacán de Ocampo'],
  [62000, 62999, 'Morelos'],
  [63000, 63999, 'Nayarit'],
  [64000, 67999, 'Nuevo León'],
  [68000, 71999, 'Oaxaca'],
  [72000, 75999, 'Puebla'],
  [76000, 76999, 'Querétaro'],
  [77000, 77999, 'Quintana Roo'],
  [78000, 79999, 'San Luis Potosí'],
  [80000, 82999, 'Sinaloa'],
  [83000, 85999, 'Sonora'],
  [86000, 86999, 'Tabasco'],
  [87000, 89999, 'Tamaulipas'],
  [90000, 90999, 'Tlaxcala'],
  [91000, 96999, 'Veracruz de Ignacio de la Llave'],
  [97000, 97999, 'Yucatán'],
  [98000, 99999, 'Zacatecas'],
];

function inferStateFromPrefix(cp) {
  const num = parseInt(cp, 10);
  if (Number.isNaN(num)) return '';
  const match = CP_STATE_RANGES.find(([min, max]) => num >= min && num <= max);
  return match ? match[2] : '';
}

async function fetchWithTimeout(url, options = {}, timeoutMs = 4500) {
  const controller = new AbortController();
  const id = setTimeout(() => controller.abort(), timeoutMs);
  try {
    return await fetch(url, { ...options, signal: controller.signal });
  } finally {
    clearTimeout(id);
  }
}

/**
 * Consulta un código postal mexicano de 5 dígitos.
 * @param {string} rawCp
 * @returns {Promise<{ found: boolean, estado: string, municipio: string, colonias: string[] }>}
 */
export async function lookupPostalCode(rawCp) {
  const cp = String(rawCp || '').replace(/\D/g, '');
  if (!/^\d{5}$/.test(cp)) {
    return { found: false, estado: '', municipio: '', colonias: [] };
  }

  if (cpCache.has(cp)) {
    return cpCache.get(cp);
  }

  // 1. Fuente principal: Postali (SEPOMEX oficial con CORS abierto)
  try {
    const res = await fetchWithTimeout(`https://postali.app/api/v1/mx/cp/${cp}`);
    if (res.ok) {
      const data = await res.json();
      const estado = (data?.estado || '').trim();
      const municipio = (data?.municipio || '').trim();
      const colonias = Array.isArray(data?.asentamientos)
        ? [...new Set(data.asentamientos.map((a) => (a?.nombre || '').trim()).filter(Boolean))]
        : [];

      if (estado || municipio) {
        const result = { found: true, estado, municipio, colonias };
        cpCache.set(cp, result);
        return result;
      }
    }
  } catch (_) {
    // Continuar al respaldo si falla o expira el tiempo
  }

  // 2. Respaldo: Zippopotam + Nominatim
  let estado = '';
  let municipio = '';
  let colonias = [];

  try {
    const [zipRes, nomRes] = await Promise.allSettled([
      fetchWithTimeout(`https://api.zippopotam.us/mx/${cp}`),
      fetchWithTimeout(
        `https://nominatim.openstreetmap.org/search?postalcode=${cp}&country=Mexico&format=json&addressdetails=1&limit=1`
      ),
    ]);

    if (zipRes.status === 'fulfilled' && zipRes.value.ok) {
      const zipData = await zipRes.value.json();
      if (Array.isArray(zipData?.places) && zipData.places.length > 0) {
        estado = (zipData.places[0].state || '').trim();
        colonias = [
          ...new Set(zipData.places.map((p) => (p['place name'] || '').trim()).filter(Boolean)),
        ];
      }
    }

    if (nomRes.status === 'fulfilled' && nomRes.value.ok) {
      const nomData = await nomRes.value.json();
      if (Array.isArray(nomData) && nomData.length > 0 && nomData[0].address) {
        const addr = nomData[0].address;
        if (!estado) estado = (addr.state || '').trim();
        municipio = (addr.county || addr.borough || addr.city || addr.town || '').trim();
      }
    }
  } catch (_) {
    // Ignorar error de red
  }

  if (!estado) {
    estado = inferStateFromPrefix(cp);
  }

  const found = Boolean(estado && municipio);
  const result = { found, estado, municipio, colonias };
  if (found) {
    cpCache.set(cp, result);
  }
  return result;
}
