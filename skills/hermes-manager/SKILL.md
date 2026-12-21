---
name: hermes-manager
description: Configure a ponte privada do Hermes Manager no Linux.
version: 1.4.0
platforms: [linux]
metadata:
  hermes:
    tags: [hermes-manager, android, setup]
---

# Configurar o Hermes Manager

Use quando o dono pedir para preparar, verificar ou retomar a ponte do app Android. É um roteiro para usar **localmente**, sem instalação da skill. Sem anexo, [baixe e verifique o kit da release oficial](../../docs/AGENTE.md#download-pelo-agente). Se já recebeu o ZIP de fontes confiável ou a pasta verificada, use essa cópia. Não procure o pacote em repositórios de terceiros. Não peça credenciais, conteúdo do convite ou histórico. Se a ferramenta não opera no computador certo, informe o bloqueio.

## Preparar e pedir consentimento

- Siga [o guia do agente](../../docs/AGENTE.md) para extrair e conferir o pacote. Leia [segurança](../../SECURITY.md) e [modos](../../bridge/PROVIDERS.md). Use a raiz do pacote como diretório de trabalho; nunca execute um caminho enviado como texto de shell sem escape.
- Rode `python3 -IB bridge/agent_setup.py check`. Se `installation=gerenciado`, use `status` e não faça setup. Se `externo` ou `incompleto_ou_externo`, siga a recuperação do guia. Em instalação nova, exija `manual_ready=true`. Se faltar algo, explique sem exibir caminhos pessoais, IPs, nomes ou logs. Não mude rede, contas, Gateway ou perfis.
- Pergunte numa única mensagem: “Você autoriza baixar as dependências para uma venv privada, criar estado e convite e iniciar a ponte somente leitura no Tailscale (TCP 38443)? Escolha **atividade** (`none`), **Claude** (`anthropic`) ou **Codex** (`codex`). Posso incluir títulos privados? Por padrão não. Quer que ela inicie a cada login via systemd de usuário ou só nesta sessão?” Só ofereça persistência com `persistent_ready=true`. Explique que o saldo exige uma fonte separada. Confirme rede já restrita ao telefone e ausência de outra ponte, inclusive com estado fora do padrão.
- Pare até receber aprovação inequívoca e modo. Não deduza modo de modelos ou credenciais. `--approve` registra a decisão no comando, não substitui a permissão. Nunca use `sudo`, `--allow-restart`, `loginctl`, cron ou uma alternativa oculta.

## Executar e verificar

1. Para uma instalação nova aprovada, execute `python3 -IB bridge/agent_setup.py apply --approve --provider none`, substituindo `none` pelo modo escolhido. Acrescente `--titles` e/ou `--persist` **somente** com autorização específica. Não rode `manager.py setup` em paralelo. Não altere a `statusLine` do Claude Code: qualquer integração é outra tarefa, com proposta e autorização próprias.
2. **Claude, antes de entregar o convite:** faça a pergunta separada em [Opção do proprietário](../../bridge/PROVIDERS.md#opção-do-proprietário-nunca-automática) sobre uso exclusivo da assinatura na rota direta. A declaração é opcional e só vale com confirmação expressa. Só especifique a duração de cache se conhecida e confirmada. Se houver dúvida, deixe os campos indefinidos e explique a limitação. Use os comandos no [guia do agente](../../docs/AGENTE.md). Não altere autenticação ou `statusLine`.
3. Se `next=serve`, execute `python3 -IB bridge/agent_setup.py serve --approve` como processo acompanhado pelo terminal do agente. Guarde a referência para parar apenas esse processo. Sem suporte a processos duradouros, explique que o terminal deve permanecer aberto; não finja persistência. Se `--persist`, o kit inicia e verifica o serviço. Em erro, pare e consulte a recuperação; não improvise comandos de sistema.
4. Rode `python3 -IB bridge/agent_setup.py status` em outro processo. Aguarde alguns segundos e repita uma vez se ainda estiver iniciando. Exija `tls=true`; para persistência também `service=true` e `enabled=true`. Se `paired=false`, indique **apenas** `~/.local/state/hermes-manager/pair.json`. Nunca leia nem envie o arquivo, tokens, bancos, configurações privadas ou chaves. Só o dono transfere o convite em privado, escolhe **Escolher arquivo de vínculo** e sincroniza. Oriente apagar as cópias transferidas após o vínculo.
5. Após confirmação, execute `status` de novo. Informe `paired`, `synced`, `collection` e `plan_sample` separadamente; não prometa coleta nem saldo a partir de TLS. Indique quando sincronizar de novo e como parar ou retomar. Não gere consumo de teste nem faça consultas pagas. Para retirar o serviço, obtenha autorização específica antes do `rollback` descrito no guia.