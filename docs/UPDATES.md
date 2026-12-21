# Atualizações do app Android

O Hermes Manager consulta a última publicação estável de `TchelloSimis/HermesManager` ao iniciar e a cada entrada em **Ajustes**, por toque ou gesto concluído. A **Busca automática** vem ligada. Um ponto na engrenagem indica uma versão mais nova, inclusive quando Ajustes está selecionado. O leitor de tela anuncia a atualização. A linha **Atualizações** mostra a versão disponível ou, sem novidade confirmada, a instalada.

Abra **Ajustes → Aplicativo → Atualizações** para comparar versões, consultar o resultado da busca ou desativar a busca automática. **Buscar agora** funciona mesmo com a opção desligada. Religá-la solicita uma consulta. Buscas simultâneas compartilham a mesma tentativa; desligar a opção não interrompe uma consulta em andamento. Redesenhar a tela, abrir a ficha, tocar na aba já selecionada ou cancelar um gesto não inicia outra consulta. Não há serviço periódico nem notificação do Android.

Quando há atualização, **GitHub** abre a página da publicação no navegador ou no aplicativo associado. O Hermes Manager não baixa nem instala APKs. Antes de instalar uma atualização por conta própria, confira a origem, a assinatura e as instruções da publicação. A consulta não atualiza a ponte do computador.

## Privacidade e falhas

- A consulta HTTPS sai do aparelho, não da ponte. O GitHub vê o IP de saída, o repositório consultado, o horário e cabeçalhos HTTP, incluindo o identificador genérico `Hermes-Manager`. A requisição não envia a versão instalada, credenciais, cookies, conteúdo de conversas, nomes de perfis, dados de uso ou vínculo. Abrir a página é outra ação: o navegador ou aplicativo externo pode usar sua própria sessão.
- O app guarda nas preferências privadas a opção automática, o repositório, horários, a última tag confirmada, a versão anunciada da ponte, uma mensagem local de falha e o prazo de espera. Não guarda o corpo da resposta. Uma falha aparece na ficha, mas não apaga a última versão confirmada. O ponto e o link permanecem até uma consulta válida substituir a tag ou a versão instalada alcançá-la. Uma tag de outro repositório nunca é usada.
- **Versão pública indisponível** (404) pode significar que o repositório ainda não foi publicado, não é público ou não tem uma versão estável publicada. Isso **não** confirma que o app esteja atualizado. Falhas de conexão, tempo esgotado, resposta inválida e redirecionamentos também não confirmam a versão. Tente novamente mais tarde. A sincronização com o computador é independente.
- Em 403 ou 429 a consulta faz uma pausa, com indicação de horário. A API pública normalmente limita consultas sem autenticação a 60 por hora por IP, compartilhadas com outros clientes. O app considera `Retry-After` em segundos e, com cota zerada, `X-RateLimit-Reset`, com pausa de 1 minuto a 24 horas. Mesmo uma consulta bem-sucedida que esgote a cota bloqueia novas buscas até o horário de reposição informado (no máximo 24 horas). A pausa vale para buscas manuais e automáticas e sobrevive à reabertura do app. Não há repetição automática imediata.

## Para quem compila ou publica

Configure `release_repo` em `android/res/values/pace.xml` antes de compilar: use `owner/repo` do seu projeto público, sem URL, ou uma string vazia para remover a linha e desabilitar consultas. Um valor inválido também desabilita a função. A versão instalada vem do `versionName` do pacote Android.

O app faz `GET https://api.github.com/repos/{owner}/{repo}/releases/latest` sem seguir redirecionamentos, com `Accept: application/vnd.github+json` e versão de API `2026-03-10`. Limites: 5 s para conexão, 6 s por leitura, 512 KiB de corpo e 15 s para aceitar o resultado na interface. Respostas tardias são descartadas. O fluxo não usa o executor da sincronização nem reconstrói a tela ou reabre diálogos ao receber uma resposta.

Publique a versão estável como **Latest**. O app consulta apenas a publicação apontada por esse endpoint, não procura a maior tag em todo o histórico. Exige `draft: false`, `prerelease: false` e `tag_name` no formato `v1.2.3` ou `1.2.3`, sem zeros à esquerda, sufixos ou metadados. Compara os três números em ordem; `2.10.0` supera `2.9.9`, e a final `1.1.0` supera a instalada `1.1.0-rc1`. Metadados `+build` da instalada não dão precedência. Versão igual ou anterior não gera convite. Uma versão instalada não reconhecida impede a consulta. A página é montada como `https://github.com/{owner}/{repo}/releases/tag/{tag}`; a resposta não controla o domínio, o caminho-base nem fornece links de download ao app.

Referências do GitHub: [última publicação](https://docs.github.com/en/rest/releases/releases#get-the-latest-release) e [limites da API REST](https://docs.github.com/en/rest/using-the-rest-api/rate-limits-for-the-rest-api).

## Ponte do computador

A consulta autenticada de estado do Gateway informa `bridge_version`. Uma resposta de estado válida das versões anteriores a 1.2 não tem esse campo. O app reconhece esse formato antigo e compara as versões identificadas com a da ponte que acompanha o APK. O aviso fica na aba Gateway e desaparece após a próxima consulta bem-sucedida com uma ponte atual. Uma falha de conexão não é indício de versão antiga.

Para detectar uma versão de ponte posterior ao próprio APK, o app reaproveita a consulta de atualização do app. A descrição da release estável precisa de uma única linha `Bridge: X.Y.Z`. Só vale uma versão numérica válida, no máximo igual à da release, do mesmo repositório e com consulta válida nas últimas 24 horas. Nenhuma URL ou instrução da descrição é executada. A versão do APK sozinha não indica atualização da ponte. Não há consulta externa adicional ao abrir Gateway.

Peça a atualização ao Hermes que roda no computador, com o kit verificado. Preserve as chaves, o banco e a identidade da instalação. Não use a instalação inicial por cima da antiga nem refaça o vínculo. O agente deve identificar o método original de instalação e explicar a troca e a reversão antes de interromper a ponte. Reiniciar o Gateway não atualiza a ponte.
