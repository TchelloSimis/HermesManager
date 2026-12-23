# Segurança e privacidade

O Hermes Manager é um cliente pessoal, não um serviço multiusuário. Não exponha a ponte à internet. O modelo de confiança pressupõe computador e telefone sob seu controle, distribuidor de APK confiável, rede privada com regras restritas e um único telefone principal. [Aparelhos adicionais](docs/DEVICES.md) do mesmo dono recebem o mesmo histórico em modo de leitura, inclusive títulos se habilitados. Não execute a ponte como administrador nem em uma pasta gravável por terceiros.

## Instalação assistida e avisos de versão

A configuração assistida roda no computador em que o agente tem permissão para trabalhar. Verifique a origem do pacote antes de permitir sua execução. Em particular, uma lista de hashes ao lado de arquivos não comprova a autoria da entrega. Não delegue ao agente o transporte do `pair.json` nem de `device-*.json`. A busca automática de versões, ao iniciar o aplicativo e ao entrar em Ajustes, pode ser desativada em **Ajustes → Atualizações**. Tanto ela como a busca manual acessam a API pública do GitHub; como em qualquer consulta HTTPS, o serviço pode observar o IP de origem. [Detalhes](docs/UPDATES.md).

## O que circula

A ponte consulta o banco do perfil principal em modo de leitura e mantém um banco próprio. O cliente recebe leituras do plano disponíveis, horários, modelos, contadores, origens e identificadores pseudonimizados para agrupar atividade. O conteúdo das mensagens não é enviado ao telefone. A ponte pode enviar identificadores pseudônimos dos subagentes associados a cada intervalo. Esses identificadores permitem correlacionar intervalos do mesmo participante e não tornam o histórico anônimo. `--titles` permite também títulos salvos, canal e nomes de rotinas. Um título pode conter informação privada; os filtros não garantem anonimato. Atividade antiga não é importada como consumo novo.

Consultas são feitas por HTTPS com certificado do convite e requisições assinadas. O convite inicial contém um segredo de uso privado. A primeira chave vinculada ocupa a vaga; a chave de leitura não pode autorizar controle. As chaves do telefone são protegidas pelo Android Keystore. O app abre sem senha adicional. **Capturas de tela e miniaturas em Recentes são permitidas**. Não compartilhe imagens com nomes ou dados privados. Uma pessoa com o aparelho desbloqueado poderá consultar o histórico.

O app guarda no aparelho as previsões emitidas para compará-las depois com o saldo observado. A retenção é de até 70 dias para a janela de 5 horas e até 90 dias para as outras séries, com poda durante a operação. Isto não é apagamento criptográfico e não remove originais do Hermes, backups, exportações, o vínculo ou cópias do convite. O armazenamento privado do app e as permissões do sistema protegem os arquivos; não há criptografia adicional garantida para os bancos. No computador, mantenha o estado fora de diretórios sincronizados e do repositório.

## Perda ou incidente

Para um aparelho **adicional** perdido, bloqueie-o na rede privada e [revogue o ID](docs/DEVICES.md) na ponte. Isso não apaga o histórico em cache. Se houve exposição do computador, telefone principal ou das chaves de administração:

1. Desligue a ponte; revogue o acesso do dispositivo na rede privada. Não confie apenas em apagar o convite: ele não revoga uma chave já vinculada.
2. Não reutilize o estado comprometido. Para recomeçar, use uma pasta privada nova e um cliente ainda não vinculado. Apagar dados locais do app remove o cache, apelidos e chaves do telefone; faça isso apenas por decisão do proprietário, quando aceitar a perda.
3. Não anexe a issues logs completos, `state.db`, `pace.db`, prompts, certificados privados, convites, segredos, arquivos de assinatura ou dados de outra conta. Informe apenas versões, plataforma, código de erro sanitizado e passos sintéticos. Falha de segurança deve ser comunicada em privado ao mantenedor, sem publicar detalhes sensíveis.