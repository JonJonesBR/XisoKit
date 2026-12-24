# Backlog

O que ainda falta fazer no XisoKit. Itens concluídos não ficam aqui.

## Validação no aparelho

- [ ] Instalar o APK 1.4.0 e testar: abrir `.iso` pelo gerenciador, converter com a tela apagada, verificar, extrair, cancelar pela notificação, copiar o relatório e trocar o idioma.
- [ ] Gravar num cartão de memória ou pendrive, de preferência um em FAT32, com uma imagem de mais de 4 GB.
- [ ] Confirmar que a pasta parcial é apagada ao cancelar ou falhar a extração (e que a mensagem avisa quando o provedor não deixa apagar).
- [ ] Conferir o “Abrir com” em pelo menos dois gerenciadores (Files by Google, Material Files etc.), tanto para `application/x-iso9660-image` quanto para `.iso` entregue como `application/octet-stream`.

## Decisões já tomadas, pendentes de teste

- [ ] Subir `targetSdk` para 37 depois de testar no Android 17. Hoje é 36 de propósito; o motivo está no `lint.xml`.
- [ ] Reavaliar Gradle/AGP quando houver uma combinação nova validada. Hoje Gradle 9.7.0 e AGP 9.3.3 estão pinados, e o aviso de versão nova está silenciado no `lint.xml`.

## Ideias

- [ ] Release estável por tag (o workflow já publica quando uma tag `v*` é criada).
