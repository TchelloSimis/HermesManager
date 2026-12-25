# Hermes Manager 1.7.4

Bridge: 1.4.1

Em **Atividade → Conversas**, o detalhe agora mostra o mesmo percentual semanal parcial da lista. O subtotal do filtro, os modelos e os subagentes somam só os intervalos com estimativa até a última leitura. **Até HH:mm** indica que só faltam registros posteriores à leitura. **Parcial** indica lacunas até esse horário. Sem estimativa, o app não mostra zero. A janela de 5 h e os totais que exigem atribuição completa não mudaram.

A ponte padrão continua na versão 1.4.1. O kit inclui também a [variante Pace 1.5.7](../pace/) para auditoria. Em um mesmo ciclo, a Pace pode manter uma estimativa provisória após uma única lacuna de mais de 15 e até 25 minutos entre leituras iguais, se já houver um ajuste válido e os registros forem conciliáveis. Não interpola leituras nem usa a lacuna para treino ou validação.

Instale o APK sobre a versão anterior, sem refazer o vínculo.

Android 11 ou superior · `br.com.tchello.pace` · `versionCode 33` · [Instalação](SETUP.md) · [Atualizações](UPDATES.md)
