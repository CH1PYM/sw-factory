# Starší událost nepřepíše novější

Status: needs-triage

## Proč

`usage-service` si uloží limit z události, která přijde poslední. Když se pořadí poruší (přidané partitions, zpráva vrácená z odložených), zákazník s tarifem MAX uvidí limit z tarifu PLUS.

## Má platit

- [ ] `SubscriptionChanged` nese číslo verze služby, které s každou změnou tarifu roste.
- [ ] Když `usage-service` dostane verzi nižší nebo stejnou, než už má, uložený limit se nezmění.
- [ ] Událost bez verze ze starší `order-service` se zpracuje jako dosud.
- [ ] První událost pro neznámou službu se vždy uloží.

## Mimo rozsah

- Verze v `CustomerRegistered`, zákazník má jen jednu událost.
- Změna počtu partitions.

## Kde začít

- `order-service`: `ActivationResultListener.publishChange`, `MobileSubscription.version`
- `usage-service`: `KnownSubscriptions.kt`
- Past: `@Version` se zvýší až při zápisu do databáze. Hodnota přečtená před ním je stará.
- Pole `version` v obálce události znamená verzi formátu, ne dat. Nové pole patří do `data` pod jiným názvem.

## Výsledek

- Prošlo napoprvé:
- Vráceno z review:
- Čas a cena:
- Co musel udělat člověk:

## Comments
