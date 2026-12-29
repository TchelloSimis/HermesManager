# Hermes Manager · atualização da ponte 1.5.12

Instale o APK do Hermes Manager por cima do Hermes Pace, sem desinstalar nem gerar convite. O vínculo e o início da série continuam os mesmos. Capturas de tela e a prévia em Recentes podem exibir nomes e saldos. Subagentes entram na conversa de origem quando o vínculo é confirmado. A ponte recupera o título salvo da conversa ativa mesmo se ela começou antes da coleta, sem importar o consumo anterior.

- **Abrir e consultar**: com o celular desbloqueado, o app mostra o saldo salvo e atualiza pela rede privada. Na primeira sincronização após a atualização, a chave anterior pode exigir um desbloqueio recente do próprio celular. Se o Manager pedir isso, bloqueie e desbloqueie o telefone normalmente e toque em atualizar. Não é preciso reiniciar o Gateway. Qualquer pessoa com acesso ao telefone desbloqueado poderá ver o histórico.
- **Reiniciar**: a confirmação no Gateway é seguida da autenticação do Android. Cancelar não envia uma solicitação. Se faltar confirmação de um pedido, consulte o estado em vez de repetir.
- **Plano**: o primeiro ponto é o saldo oficial, mesmo no meio da semana. A linha pontilhada Ideal distribui o limite por igual até a renovação natural. Não é uma previsão. A curva Habitual compara o uso em horários semelhantes. A previsão depende de dados contínuos e pode cobrir só parte do período. Lacunas e mudanças de ciclo reduzem o histórico aproveitável.
- **Recibos sem sessão**: em Todas as origens, turnos isolados com recibos completos e sem contador sobreposto aparecem sem vínculo e sem percentual. A projeção é refeita a cada sincronização e cede lugar a contadores tardios.
- **Atividade**: os percentuais atribuídos são estimativas, não lançamentos da conta. A coleta conserva até 90 dias. Nem o app nem as estimativas alteram a renovação ou o Auto Reset.

A ponte precisa da atualização correspondente no computador. Somente para manutenção, no pacote verificado: `bash Atualizar.sh conferir`; para instalar mantendo o controle remoto, `bash Atualizar.sh instalar --allow-restart`; para somente consulta, `bash Atualizar.sh instalar`. Não publique dados, arquivos de vínculo ou backups.
