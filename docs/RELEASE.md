# Hermes Manager 1.7.3

Bridge: 1.4.1

O calendário de **Atividade** reconhece a hora da renovação quando há leituras próximas de 100% e 0% com mudança de prazo. O consumo continua separado por ciclo. Lacunas reais permanecem parciais.

Na lista de conversas, **% parcial** mostra apenas a parte já estimada quando ainda há lançamentos sem percentual. Ela não entra como valor completo nos totais. O traço continua indicando ausência de estimativa, não consumo zero.

A ponte pública 1.4.1 recupera o trecho final antes do teto ou da renovação quando já existe um ajuste ativo, os registros são conciliáveis e há consumo medido suficiente. Não transfere saldo entre ciclos.

O kit também inclui os [fontes e testes da variante Pace 1.5.6](../pace/) para auditoria. Ela não substitui a ponte padrão.

Instale o APK sobre a versão anterior e atualize a ponte pública com o kit desta versão, sem refazer o vínculo.

Android 11 ou superior · `br.com.tchello.pace` · `versionCode 32` · [Instalação](SETUP.md) · [Atualizações](UPDATES.md)
