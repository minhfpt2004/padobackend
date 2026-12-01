function doPost(event) {
  try {
    const body = event && event.postData && event.postData.contents;
    if (!body || body.length > 4096) {
      return result_(false);
    }

    const { timestamp, payload, signature } = JSON.parse(body);
    const secret = PropertiesService.getScriptProperties().getProperty('APPS_SCRIPT_OTP_SECRET');
    if (!secret || secret.length < 32 || !Number.isSafeInteger(timestamp) ||
        Math.abs(Date.now() / 1000 - timestamp) > 90 ||
        typeof payload !== 'string' || typeof signature !== 'string') {
      return result_(false);
    }

    const expected = Utilities.base64Encode(Utilities.computeHmacSha256Signature(
      timestamp + '.' + payload, secret, Utilities.Charset.UTF_8
    ));
    if (!signatureMatches_(expected, signature)) {
      return result_(false);
    }

    const { email, otp, expiresInMinutes } = JSON.parse(payload);
    if (typeof email !== 'string' || email.length > 254 ||
        !/^[^\s@,;<>"]+@[^\s@,;<>"]+\.[^\s@,;<>"]+$/.test(email) ||
        typeof otp !== 'string' || !/^[0-9]{6}$/.test(otp) ||
        !Number.isSafeInteger(expiresInMinutes) || expiresInMinutes < 1 ||
        !claimSignature_(signature)) {
      return result_(false);
    }

    MailApp.sendEmail({
      to: email,
      subject: '[PADO] Mã xác minh đăng ký',
      body: [
        'Bạn vừa yêu cầu tạo tài khoản PADO.',
        'Mã xác minh của bạn là: ' + otp,
        'Mã có hiệu lực trong ' + expiresInMinutes + ' phút. Vui lòng giữ bí mật mã này.',
        'Nếu bạn không thực hiện yêu cầu này, hãy bỏ qua email.'
      ].join('\n\n'),
      name: 'PADO'
    });
    return result_(true);
  } catch (error) {
    // Avoid recording recipient addresses, codes or signed request bodies.
    console.warn('PADO OTP web app could not complete a request.');
    return result_(false);
  }
}

function signatureMatches_(expected, received) {
  if (expected.length !== received.length) {
    return false;
  }
  let difference = 0;
  for (let index = 0; index < expected.length; index++) {
    difference |= expected.charCodeAt(index) ^ received.charCodeAt(index);
  }
  return difference === 0;
}

function claimSignature_(signature) {
  const lock = LockService.getScriptLock();
  if (!lock.tryLock(2000)) {
    return false;
  }
  try {
    const cache = CacheService.getScriptCache();
    if (cache.get(signature)) {
      return false;
    }
    cache.put(signature, 'used', 181);
    return true;
  } finally {
    lock.releaseLock();
  }
}

function result_(ok) {
  return ContentService.createTextOutput(JSON.stringify({ ok: ok }))
    .setMimeType(ContentService.MimeType.JSON);
}
