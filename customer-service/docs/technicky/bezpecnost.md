# Přihlášení a oprávnění

## Kdo je kdo

- **OAuth2** řeší, jak aplikace získá přístup k API. **OpenID Connect** k tomu přidává, kdo je přihlášený.
- **Keycloak** (authorization server) ověří heslo a vydá token.
- **Naše služby** (resource server) token jen ověřují. Heslo nikdy nevidí.

## Přihlášení: Authorization Code s PKCE

```
aplikace ──► Keycloak: přihlas uživatele (+ otisk náhodného tajemství)
uživatel zadá heslo na stránce Keycloaku
Keycloak ──► aplikace: jednorázový kód
aplikace ──► Keycloak: kód + původní tajemství
Keycloak ──► aplikace: access token (5 minut) + refresh token
```

**PKCE** chrání před krádeží kódu: bez původního tajemství je k ničemu.

`./dev.sh token jana` používá zjednodušený *password grant*, kde heslo projde přes klienta. Je to jen pomůcka pro příkazovou řádku, do skutečné aplikace nepatří.

## Co je v tokenu

JWT má tři části: hlavičku, obsah a podpis. Obsah je jen zakódovaný, **ne zašifrovaný**, takže do něj nepatří nic tajného.

```json
{
  "iss": "http://localhost:8180/realms/selfcare",
  "aud": "selfcare-api",
  "sub": "7b5f6428-…",
  "exp": 1798390000
}
```

Služba při každém požadavku ověří:

| Údaj | Proč |
|---|---|
| podpis | token vydal Keycloak a nikdo ho nezměnil; veřejný klíč si služba stáhne a zapamatuje |
| `iss` | vydal ho náš Keycloak, ne cizí |
| `aud` | je určený pro naše API, ne pro jinou aplikaci |
| `exp` | ještě platí |

Keycloaku se přitom neptá, takže ho nezatěžuje a přežije jeho krátký výpadek. Cena: vydaný token nejde hned zneplatnit, proto platí jen 5 minut.

## Autentizace nestačí

Platný token říká, *kdo* se ptá. Neříká, jestli smí vidět *tenhle* objekt. Chybějící kontrola vlastníka (IDOR) patří k nejčastějším dírám v API.

U nás vlastníka ověřuje každé čtení: přímo v SQL (`owner_user_id = :owner`) nebo přes `takeIf { it.ownerUserId == userId }`. Cizí objekt vrací stejnou odpověď jako neexistující, aby se nedalo zjistit, že existuje.

## Proč token ověřuje každá služba

Gateway token jen předává. Kdyby ho kontrolovala jen ona, stačilo by dostat se do vnitřní sítě a všechno by bylo otevřené.

`Customer` a `User` jsou dvě různé věci. `sub` je identita v Keycloaku, `customer.user_id` ji spojuje se zákazníkem. Ostatní služby se vazbu dozví z události `CustomerRegistered`.

## Co chybí do produkce

- HTTPS všude a šifrované spojení do Kafky (TLS) s přihlášením služeb (SASL) a oprávněním na topicy.
- Hesla ze správce tajemství. Ta v `infra/` jsou jen pro lokální vývoj.
- Omezení počtu požadavků na uživatele.
- Záznam o tom, kdo co změnil.

## Zkontroluj se

- Proč se access token vydává jen na pár minut?
- Co by se stalo bez kontroly `aud`?
- Kde všude by šlo přečíst cizí data, kdyby kontrola vlastníka chyběla?
