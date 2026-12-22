LibreOffice 저장소의 서명 시험 문서다(MPL 2.0). `xmlsecurity/qa/unit/signing/data/`에서 그대로 가져왔다.

- `good.odt`: RSA-SHA1 서명, 내용 그대로
- `bad.odt`: `good.odt`의 `content.xml`을 서명 후 고친 것
- `good-xades.odt`: RSA-SHA256, XAdES
- `goodGPG.odt`: OpenPGP 서명(앱이 확인하지 못하는 방식)
