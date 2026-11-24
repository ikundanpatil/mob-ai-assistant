export class MultipartError extends Error {
  constructor(statusCode, code, message) {
    super(message);
    this.name = "MultipartError";
    this.statusCode = statusCode;
    this.code = code;
  }
}

/**
 * Extracts multipart boundary parameter from Content-Type header.
 */
export function extractMultipartBoundary(contentTypeHeader) {
  if (typeof contentTypeHeader !== "string") return null;
  const lower = contentTypeHeader.toLowerCase();
  if (!lower.startsWith("multipart/form-data")) return null;
  const match = contentTypeHeader.match(/boundary=(?:"([^"]+)"|([^;\s]+))/i);
  const boundary = (match && (match[1] || match[2]) ? (match[1] || match[2]).trim() : "");
  return boundary.length > 0 && boundary.length <= 128 ? boundary : null;
}

/**
 * Reads an HTTP request stream into a Buffer with strict byte limit enforcement.
 */
export async function readBoundedBody(req, maxBytes) {
  const declaredLen = Number.parseInt(String(req.headers["content-length"] || ""), 10);
  if (Number.isFinite(declaredLen) && declaredLen > maxBytes) {
    throw new MultipartError(413, "payload_too_large", "Request body exceeds maximum allowed upload size.");
  }

  const chunks = [];
  let total = 0;
  for await (const chunk of req) {
    const buf = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
    total += buf.length;
    if (total > maxBytes) {
      throw new MultipartError(413, "payload_too_large", "Request body exceeds maximum allowed upload size.");
    }
    chunks.push(buf);
  }
  return Buffer.concat(chunks, total);
}

/**
 * Bounded RFC-7578 multipart/form-data parser preserving raw binary file bytes.
 */
export function parseMultipartFormData(rawBuffer, contentTypeHeader, maxFileBytes) {
  const boundary = extractMultipartBoundary(contentTypeHeader);
  if (!boundary) {
    throw new MultipartError(400, "invalid_multipart", "Expected multipart/form-data with valid boundary.");
  }

  const boundaryMarker = Buffer.from(`--${boundary}`, "latin1");
  const fields = new Map();
  const files = new Map();

  let cursor = rawBuffer.indexOf(boundaryMarker);
  if (cursor === -1) {
    throw new MultipartError(400, "invalid_multipart", "Malformed multipart body: missing boundary.");
  }

  while (cursor !== -1) {
    const afterMarker = cursor + boundaryMarker.length;
    if (afterMarker + 2 <= rawBuffer.length &&
      rawBuffer[afterMarker] === 0x2d &&
      rawBuffer[afterMarker + 1] === 0x2d
    ) {
      // Closing boundary `--boundary--`
      break;
    }

    let partStart = afterMarker;
    if (rawBuffer[partStart] === 0x0d && rawBuffer[partStart + 1] === 0x0a) {
      partStart += 2;
    } else if (rawBuffer[partStart] === 0x0a) {
      partStart += 1;
    } else {
      throw new MultipartError(400, "invalid_multipart", "Malformed multipart part delimiter.");
    }

    const nextBoundary = rawBuffer.indexOf(boundaryMarker, partStart);
    if (nextBoundary === -1) {
      throw new MultipartError(400, "invalid_multipart", "Unterminated multipart section.");
    }

    let partEnd = nextBoundary;
    if (partEnd >= 2 && rawBuffer[partEnd - 2] === 0x0d && rawBuffer[partEnd - 1] === 0x0a) {
      partEnd -= 2;
    } else if (partEnd >= 1 && rawBuffer[partEnd - 1] === 0x0a) {
      partEnd -= 1;
    }

    const partBuf = rawBuffer.subarray(partStart, partEnd);
    let headerEnd = partBuf.indexOf(Buffer.from("\r\n\r\n", "latin1"));
    let headerSepLen = 4;
    if (headerEnd === -1) {
      headerEnd = partBuf.indexOf(Buffer.from("\n\n", "latin1"));
      headerSepLen = 2;
    }
    if (headerEnd === -1) {
      throw new MultipartError(400, "invalid_multipart", "Malformed multipart headers.");
    }

    const headersRaw = partBuf.subarray(0, headerEnd).toString("utf8");
    const bodySlice = partBuf.subarray(headerEnd + headerSepLen);
    const { disposition, contentType } = parsePartHeaders(headersRaw);
    const fieldName = disposition.name;
    if (!fieldName) {
      throw new MultipartError(400, "invalid_multipart", "Multipart field missing name parameter.");
    }

    if (disposition.filename !== null) {
      if (bodySlice.length > maxFileBytes) {
        throw new MultipartError(413, "file_too_large", "Uploaded audio sample exceeds maximum allowed size.");
      }
      if (!files.has(fieldName)) {
        files.set(fieldName, {
          fieldName,
          filename: sanitizeFilename(disposition.filename),
          contentType: (contentType || "application/octet-stream").split(";")[0].trim().toLowerCase(),
          buffer: Buffer.from(bodySlice)
        });
      }
    } else {
      fields.set(fieldName, bodySlice.toString("utf8"));
    }

    cursor = nextBoundary;
  }

  return { fields, files };
}

function parsePartHeaders(headersRaw) {
  const lines = headersRaw.split(/\r?\n/);
  let disposition = { name: null, filename: null };
  let contentType = null;

  for (const line of lines) {
    const colon = line.indexOf(":");
    if (colon <= 0) continue;
    const key = line.slice(0, colon).trim().toLowerCase();
    const val = line.slice(colon + 1).trim();
    if (key === "content-disposition") {
      const nameMatch = val.match(/(?:^|;)\s*name="([^"]+)"/i);
      const fileMatch = val.match(/(?:^|;)\s*filename="([^"]*)"/i);
      disposition = {
        name: nameMatch ? nameMatch[1] : null,
        filename: fileMatch ? fileMatch[1] : null
      };
    } else if (key === "content-type") {
      contentType = val;
    }
  }
  return { disposition, contentType };
}

function sanitizeFilename(rawName) {
  const base = String(rawName || "sample.m4a").split(/[/\\]/).pop() || "sample.m4a";
  const cleaned = base.replace(/[^A-Za-z0-9._-]/g, "_").slice(0, 96);
  return cleaned || "sample.m4a";
}
