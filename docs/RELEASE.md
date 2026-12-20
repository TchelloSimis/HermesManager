# Hermes Manager 1.3.1

Bridge: 1.2.0

Instale o APK sobre a versão anterior para manter o vínculo e o histórico. Quem já usa a ponte 1.2.0 só precisa atualizar o aplicativo.

## O que mudou

- **Custo equivalente de API.** Compare conversas em US$ pelas tarifas de cada modelo. O cálculo inclui a entrada, a saída e o cache do agente principal e dos subagentes. Vale também para o histórico já sincronizado.
- **Ordenação automática.** Quando o [percentual do plano](ATTRIBUTION.md) só está disponível para parte da lista, o app usa o [custo equivalente](API_COST.md). Se faltarem dados para calculá-lo, prioriza os tokens de saída.
- **Escolha de métrica.** A janela de 5 horas e a aba Atividade têm seletores independentes. Na ficha, alterne entre métricas sem mudar a ordem da lista.

## Como conferir

Em **Atividade**, toque na métrica e escolha **Custo equivalente de API**. Selecione uma hora no gráfico, abra uma conversa e compare as abas **Participantes** e **Modelos**. Em **Plano → 5 horas**, escolha outra métrica e volte a Atividade para conferir a seleção anterior.

Em uma lista ordenada manualmente por custo, o traço **—** identifica uma conversa sem preço completo. O total do período também fica indisponível se faltar uma parcela. Consulte as [tarifas e regras de contexto longo](API_COST.md).

Android 11 ou superior · `br.com.tchello.pace` · `versionCode 20` · [Instalação](SETUP.md) · [Atualizações da ponte](UPDATES.md)
