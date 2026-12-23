# Hermes Manager 1.7.0

Bridge: 1.4.1

O Chronos-3 Mini agora calcula o consumo acumulado para cada hora até a renovação. A curva usa esses valores sem arredondamento e mantém a leitura a cada 15 minutos entre eles.

Com pouco histórico, o ritmo de dias completos já pode ajustar a previsão central. A faixa continua experimental. O app separa o fim estimado do saldo do risco com uso alto e acompanha também o erro em 1, 3 e 12 horas.

A faixa pode estreitar ou ampliar conforme os erros observados em cada prazo. Antes de aplicar uma correção, o app a testa em ciclos posteriores aos usados para calculá-la. Sem evidência suficiente, mantém a faixa original.

Instale o APK por cima do anterior, sem refazer o vínculo. A atualização da ponte para 1.4.1 é necessária apenas para [adicionar aparelhos de leitura](DEVICES.md).

Android 11 ou superior · `br.com.tchello.pace` · `versionCode 29` · [Instalação](SETUP.md) · [Atualizações](UPDATES.md)
