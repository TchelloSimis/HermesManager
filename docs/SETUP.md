# Instalar o Hermes Manager no seu próprio ambiente

**Prefere que o Hermes faça a configuração?** [Envie este pedido ao seu agente](AGENTE.md). O fluxo abaixo é o manual.

Este guia é para uma instalação **nova**. Quem já tem o aplicativo vinculado deve atualizar o APK do mesmo distribuidor sem desinstalar nem refazer o pareamento. Não aponte a nova ponte para bancos de uma ponte anterior. Use uma ponte por computador e perfil principal. Para outro celular do mesmo dono, siga [Aparelhos adicionais](DEVICES.md) em vez de repetir a instalação. Não misture contas de pessoas diferentes.

## 1. Antes de começar

- Android 11 ou mais recente, bloqueio seguro configurado. Use um APK de procedência conhecida e confira seu SHA-256. [Compilar localmente](BUILD.md) é uma opção; guarde a mesma chave para todas as suas atualizações. Uma instalação com outra assinatura não atualiza a atual.
- Linux, Python 3.11 ou superior com `venv`, SQLite, OpenSSL e `cryptography`. Execute sem `sudo`, usando o mesmo usuário do Hermes. O código foi projetado para o perfil principal (`default`), com `sessions`, `messages` e contadores no `state.db` do [Hermes Agent](https://hermes-agent.nousresearch.com/docs/user-guide/features/sessions). Abra o agente ao menos uma vez antes da configuração. Não crie um banco vazio para contornar erros.
- Tailscale conectado no computador e no celular. Autorize **somente o seu celular** a acessar a porta TCP 38443 do computador nas regras da rede privada e no firewall. Não use encaminhamento público de portas, Funnel ou `0.0.0.0`. Confira o relógio dos dois dispositivos.

Extraia os fontes em uma pasta de código confiável. No terminal, na pasta que contém `README.md`, `android/` e `bridge/`:

```bash
python3 --version
openssl version
tailscale ip -4
python3 -m venv .venv
.venv/bin/python -m pip install -r bridge/requirements.txt
.venv/bin/python -IB bridge/manager.py --help
```

## 2. Criar o vínculo uma vez

Escolha **um** modo. Por exemplo, para Claude:

```bash
.venv/bin/python -IB bridge/manager.py setup --provider anthropic
```

Troque `anthropic` por `codex` ou `none` conforme o [quadro de modos](../README.md). As chaves do provedor não são necessárias. Sem `--titles`, a ponte não inclui os títulos das conversas: os rótulos podem identificar canal e horário. Para exibir os nomes salvos no Hermes, decida antes e acrescente `--titles` ao comando de setup. São metadados privados, inclusive quando uma conversa ativa começou antes da coleta.

O diretório do Hermes é `$HERMES_HOME` ou `~/.hermes`. Para outro caminho do perfil principal, informe `--hermes-home "/caminho/absoluto"` no setup. Use um diretório real, sem links. Se a detecção do IP falhar, passe `--host` seguido do IPv4 que `tailscale ip -4` mostra **neste computador**.

O comando cria `~/.local/state/hermes-manager/` fora dos fontes. Para escolher outro local privado novo, use `--state /caminho/absoluto` **antes** de `setup`, `serve` e `doctor`. Não envie a pasta. Transfira **só** o `pair.json` por canal privado direto para o telefone. Nunca o cole em chat, issue, prompt de agente ou repositório. Se outra pessoa obtiver o convite antes do vínculo, não inicie a ponte com ele.

## 3. Ligar a ponte e conectar

```bash
.venv/bin/python -IB bridge/manager.py serve
```

Mantenha esse terminal aberto. Só continue depois de ver **Ponte pronta**. No app, toque em **Escolher arquivo de vínculo**, selecione o `pair.json` e sincronize. Se o Android pedir um desbloqueio recente, bloqueie e desbloqueie o aparelho e tente sincronizar de novo. Não gere outro convite. Depois do vínculo, apague o arquivo recebido do celular e de qualquer pasta de transferência.

Em outro terminal, na mesma pasta:

```bash
.venv/bin/python -IB bridge/manager.py doctor
```

Procure `Vínculo: confirmado` e `primeira sincronização: sim`. São duas etapas distintas. Use o Hermes normalmente; depois de uma nova atividade, aguarde a próxima coleta (cerca de cinco minutos) e em **Ajustes**, toque no ícone de sincronização ao lado de **Computador**. Em **Atividade**, confira o dia. O saldo exige uma leitura **posterior** ao início: [configurar as leituras de 5 horas e da semana](../bridge/PROVIDERS.md). Sem ela, ainda é possível consultar os registros.

### Claude Code: configuração assistida opcional

Se você assina o Claude e usa o Claude Code, o Hermes pode gerar a configuração de integração com o comando abaixo. Execute com o **Python da ponte** no caminho permanente e com o mesmo estado. Este comando imprime uma sugestão local; não lê nem altera as configurações do Claude Code.

```bash
.venv/bin/python -IB bridge/plan.py --provider anthropic --state "$HOME/.local/state/hermes-manager" --suggest
```

Revise o objeto `statusLine` antes de autorizar o agente a incluí-lo nas configurações do Claude Code. Não substitua o arquivo inteiro. Se já houver uma linha personalizada, preserve-a e consulte [a opção de integração](../bridge/PROVIDERS.md). O modo `--display` mostra o percentual semanal usado ao registrar a leitura; se não for possível recebê-la, exibe “semana indisponível” sem criar um ponto artificial. A saída de `--suggest` contém caminhos locais: não a publique.

A primeira janela costuma aparecer depois da primeira resposta do Claude Code. O [contrato do Claude Code](https://code.claude.com/docs/en/statusline) não garante uma leitura nova a cada chamada: a linha pode ser redesenhada com a última informação disponível. A ponte não consulta sua assinatura em segundo plano. Não envie o JSON bruto da sessão ao agente. Confira no celular o saldo e o horário; em caso de uso esporádico a calibração pode permanecer incompleta.

## 4. Encerrar e retomar

`Ctrl+C` encerra a ponte em primeiro plano. Volte à pasta e execute `serve` novamente, **não** `setup`. O comando manual `serve` não instala serviços nem inicia o Hermes. Sem ela, o telefone mantém a última imagem local; não há atualização remota. As leituras de saldo podem ficar defasadas.

O controle de reinício só está disponível para uma instalação compatível de `hermes-gateway.service` com recarga habilitada em systemd de usuário. Se realmente precisar desse controle, encerre a ponte e, por decisão do proprietário, inicie `serve --allow-restart`. O comando remoto depende de confirmação no celular. Para revogar, encerre e inicie `serve` sem a opção. Não use um reinício real como teste.

## Se algo não funcionar

| Sintoma | Verificação local |
| --- | --- |
| Pasta de estado já existe | Use `doctor` e `serve`. Não sobrescreva chaves nem use o diretório de outra ponte. |
| Falta `state.db` ou esquema incompatível | Confirme o perfil principal e a versão do Hermes. Não envie o banco nem altere tabelas. |
| Porta ocupada ou IP indisponível | Confira Tailscale e se outra ponte está ativa. Não encerre processos desconhecidos. |
| Convite recusado | Confira origem do arquivo, permissão da rede, IP, relógios e desbloqueio recente. O convite é para um celular. |
| Há tokens, mas não há percentual | O agente não mede necessariamente a franquia do plano. Confira o modo, a janela semanal e o horário da última leitura. |
| Contadores sem título | Sem `--titles` isso é esperado. Mesmo com a opção, títulos ausentes ou filtrados não são reconstruídos das mensagens. |
| Foi preciso trocar de telefone ou conta | Interrompa a ponte e revogue o acesso do dispositivo anterior na rede privada. Consulte [segurança](../SECURITY.md). Não há migração automática nesta versão. |