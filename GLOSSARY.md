# Samoobsluha operátora

Zákazníci z řad domácností si spravují své mobilní služby: vidí tarify a spotřebu dat a objednávají změny. Názvy pojmů jsou anglicky a stejně se používají v kódu, vysvětlení je česky.

## Lidé

**Customer**:
Fyzická osoba, která má s operátorem smlouvu a platí za své služby.
_Avoid_: Client, account, user

**User**:
Přihlašovací identita, pod kterou Customer vstupuje do samoobsluhy. Každý Customer má právě jednu.
_Avoid_: Account, login, customer

## Služby

**Subscription**:
Jedna mobilní služba Customera s právě jedním telefonním číslem a jedním aktivním Tariffem. Customer jich může mít 0 až N. Typ v kódu a API se jmenuje `MobileSubscription`, protože `Subscription` je v GraphQL vyhrazené.
_Avoid_: Service, line, contract, SIM

**Tariff**:
Nabídka na paušál s měsíční cenou, datovým limitem a neomezeným voláním a SMS.
_Avoid_: Plan, product, package

**Order**:
Žádost Customera o novou Subscription, nebo o změnu Tariffu u stávající.
_Avoid_: Purchase, request

**Activation**:
Provedení Orderu v mobilní síti, které skončí potvrzením, nebo odmítnutím.
_Avoid_: Provisioning, fulfillment

## Spotřeba

**Usage**:
Množství dat, které Subscription spotřebovala v Česku. Nezahrnuje roaming, volání ani SMS.
_Avoid_: Consumption, traffic
