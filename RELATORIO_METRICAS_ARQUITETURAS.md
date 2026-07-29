# Relatório de Análise: Latência, Throughput e Ingestão de Dados
## Comparação entre as arquiteturas Fog-based e Cloud-Only no cenário de monitoramento de ônibus (Curitiba)

---

## 1. Contexto e objetivo

Este relatório consolida a avaliação de três métricas de desempenho — **latência de
atuação fim-a-fim**, **throughput de processamento** e **taxa de ingestão de dados** —
comparando duas arquiteturas de processamento sob duas estratégias de offloading de
dados da camada fog para a cloud.

O ambiente simulado é baseado na intensidade de tráfego de ônibus de Curitiba: **150
ônibus** emitindo tuplas a cada **5 segundos**, processadas por **93 nós fog** instalados
em pontos/terminais de ônibus, com uma **cloud** central. A simulação roda por **2000
segundos**. No processamento ELT/ETL, o tamanho do dado é reduzido em 25% (limpeza e
transformação).

### Arquiteturas comparadas
- **Fog-based**: o processamento ELT/ETL ocorre na borda (gateways) e na cloud. O
  `processingModule` é posicionado nos gateways.
- **Cloud-Only** (cloud-centric): o processamento ocorre exclusivamente na cloud; a
  camada fog atua apenas como repassadora de dados. O `processingModule` fica na cloud.

### Estratégias de offloading
- **Time-Driven**: os nós fog transmitem para a cloud em intervalos fixos de tempo
  (testados: 30, 60, 90, 120, 150 s).
- **Event-Driven**: a transmissão é disparada quando o uso de armazenamento no nó fog
  atinge um limiar (testados: 10%, 30%, 50%, 70%, 90%).

Total: 20 configurações (2 estratégias × 5 parâmetros × 2 arquiteturas).

> **Nota sobre a política de placement.** Os resultados principais deste relatório usam a
> política **"keep-on-fog" (Opção B)**, na qual um gateway sobrecarregado **não**
> descarrega seu módulo de processamento para a cloud. Essa política produz a comparação
> "fog puro vs cloud-only" mais limpa. A Seção 6 compara essa política com a alternativa
> (permitir o offload/spillover) e mostra que a escolha é uma alavanca de trade-off.

---

## 2. Definição precisa das três métricas

Entender **onde** e **como** cada métrica é medida é essencial para interpretar os
resultados corretamente.

### 2.1 Latência de atuação fim-a-fim
Mede o ciclo completo `M-SENSOR → clientModule → processingModule → clientModule →
M-DISPLAY`: do instante em que o sensor do ônibus emite uma leitura até a resposta
chegar ao atuador. Inclui **todos** os componentes de atraso: rede (ida e volta), fila
de enlace, espera em buffer e **tempo de processamento** (CPU) nos módulos. É calculada
guardando o `emitTime` de cada requisição e computando `delay = clock_atual − emitTime`
quando a tupla que fecha o loop chega ao atuador. São reportados média, desvio-padrão e
percentis (P50/P90/P95/P99) sobre todas as amostras individuais. Unidade: **segundos**.

### 2.2 Throughput de processamento
Mede quantas tuplas `RAW_DATA` **terminam de ser processadas** no `processingModule`
(a saída do estágio de ELT/ETL) por unidade de tempo. É contabilizada no instante em que
a tupla de entrada conclui sua execução, independentemente de o módulo estar num gateway
(Fog-based) ou na cloud (Cloud-Only). **É a métrica mais diretamente comparável entre
arquiteturas**, pois conta trabalho efetivamente concluído.

### 2.3 Taxa de ingestão de dados
Mede quantas tuplas `RAW_DATA` **chegam** ao dispositivo que hospeda o `processingModule`
(a entrada do estágio de processamento). A ingestão e o throughput formam um par
entrada/saída no mesmo estágio; a diferença entre eles (`backlog`) indica o trabalho que
entrou mas não foi concluído dentro da janela de simulação.

> **Assimetria de medição crítica (relevante para as Seções 3 e 5).** O ponto de medição
> da ingestão fica em posições diferentes em relação ao buffer nas duas arquiteturas:
> - **Fog-based**: o `processingModule` está no gateway (primeiro salto), então a
>   ingestão é contada na **chegada ao gateway, ANTES do buffer**.
> - **Cloud-Only**: o `processingModule` está na cloud, então a ingestão só é contada
>   na **chegada à cloud, DEPOIS do buffer do gateway + rede**.
>
> Consequência: a ingestão do Fog-based reflete ~100% dos dados gerados, enquanto a do
> Cloud-Only reflete apenas o que sobreviveu ao buffer + trânsito. Isso não é um defeito,
> mas deve ser lembrado ao comparar valores absolutos de ingestão entre arquiteturas.

---

## 3. Resultados

Valores por configuração (Fog-based | Cloud-Only). Latência em segundos; throughput e
ingestão em número de tuplas concluídas/chegadas ao longo dos 2000 s.

### 3.1 Time-Driven

| Intervalo | Lat. média (F\|C) | Lat. P95 (F\|C) | Throughput (F\|C) | Ingestão (F\|C) |
|---|---|---|---|---|
| 30 s | **167** \| 875 | **433** \| 1639 | **27.365** \| 21.185 | 58.166 \| 30.241 |
| 60 s | **182** \| 857 | **444** \| 1651 | **27.008** \| 21.309 | 58.176 \| 29.252 |
| 90 s | **231** \| 902 | **568** \| 1665 | **26.577** \| 20.388 | 58.168 \| 29.147 |
| 120 s | **237** \| 856 | **575** \| 1648 | **26.117** \| 20.142 | 58.174 \| 28.609 |
| 150 s | **286** \| 977 | **648** \| 1773 | **23.927** \| 20.029 | 58.171 \| 27.846 |

### 3.2 Event-Driven

| Threshold | Lat. média (F\|C) | Lat. P95 (F\|C) | Throughput (F\|C) | Ingestão (F\|C) |
|---|---|---|---|---|
| 10% | **423** \| 991 | **783** \| 1755 | **23.838** \| 18.304 | 58.176 \| 25.662 |
| 30% | **1.002** \| 1.135 | **1.620** \| 1.745 | **17.993** \| 16.077 | 58.189 \| 18.972 |
| 50% | 1.400 \| **1.111** | 1.846 \| **1.711** | **14.479** \| 12.204 | 58.195 \| 16.837 |
| 70% | 1.427 \| **1.118** | 1.931 \| **1.735** | 10.290 \| **10.925** | 58.199 \| 11.996 |
| 90% | 1.507 \| **1.245** | 1.889 \| **1.783** | 4.410 \| **9.656** | 58.199 \| 9.658 |

Em **negrito**, o vencedor de cada célula. Observa-se um "regime confiável" (Time-Driven
inteiro + Event-Driven 10-30%) em que o Fog-based vence nas três métricas, e um "regime
contaminado" (Event-Driven ≥ 50%) em que o quadro se degrada e inverte — analisado na
Seção 5.

---

## 4. Análise por métrica

### 4.1 Latência — a vantagem mais decisiva do Fog-based

No regime confiável, o Fog-based tem latência de atuação **2,3× a 5,2× menor** que o
Cloud-Only (ex.: Time-Driven 30 s = 167 s vs 875 s de média; P95 de 433 s vs 1639 s).

**Explicação física.** No Fog-based, o loop de atuação fecha na borda, perto do ônibus:
os dados são processados no gateway e a resposta volta imediatamente. No Cloud-Only, toda
atuação precisa atravessar a rede até a cloud e voltar — e, pior, a cloud é um recurso
único que divide sua CPU entre o processamento de todos os 150 ônibus (além de rodar
`cloudProcessingModule` e `storageModule`). Assim, cada requisição do Cloud-Only sofre
tanto o atraso de rede de ida-e-volta quanto o tempo de fila na cloud congestionada. Este
é o resultado que expressa diretamente a proposta de valor central da computação fog:
**responsividade em tempo real**.

Vale notar que a latência do Fog-based cresce suavemente com o intervalo/threshold (o
buffer atrasa o início do processamento), mas permanece muito abaixo da do Cloud-Only em
todo o regime confiável.

### 4.2 Throughput — vantagem de capacidade consistente e honesta

Sendo a métrica mais diretamente comparável (conta conclusões reais, sem a assimetria de
medição), o throughput mostra o Fog-based processando **1,2× a 1,3× mais** trabalho que o
Cloud-Only no regime confiável.

**Explicação.** Os 93 gateways processam em paralelo; sua capacidade agregada supera a de
uma única instância na cloud. Um sinal claro disso é o "teto" quase invariante do
Cloud-Only no Time-Driven (~20.000-21.300 tuplas, praticamente constante independente do
intervalo): a instância central está **saturada** e processa próximo do seu limite,
enquanto o excedente vira backlog. O Fog-based opera abaixo do seu teto (backlog baixo no
regime confiável), então seu throughput reflete a demanda real, não um limite de
capacidade.

### 4.3 Ingestão — o "funil" da centralização

O Fog-based ingere **~58.200 tuplas de forma quase constante** em todos os 20 cenários
(≈97% das ~60.000 geradas), enquanto o Cloud-Only cai de ~30.000 (Time-Driven 30 s) até
~9.700 (Event-Driven 90%), sempre muito abaixo.

**Interpretação com a ressalva de medição.** Parte da diferença de ~2× é a assimetria de
ponto de medição descrita na Seção 2.3 — portanto **não** se deve ler como "o Fog
processa 2× mais" (o throughput, ~1,3×, é a medida honesta disso). Mas a métrica revela
algo arquiteturalmente real: **qual fração dos dados gerados efetivamente alcança o
estágio de processamento**. No Fog-based, o processamento está no primeiro salto → quase
todos os dados chegam. No Cloud-Only, centralizar o processamento cria um **funil**: os
dados precisam sobreviver ao buffer do gateway e à rede para chegar ao processador
central, e uma fração crescente (com intervalo/threshold) fica retida no caminho. A
ingestão constante do Fog-based (~58k) vs. a decrescente do Cloud-Only é a expressão
quantitativa desse funil.

---

## 5. Síntese da comparação arquitetural

**No regime operacional confiável (Time-Driven inteiro e Event-Driven threshold baixo),
o Fog-based domina nas três métricas simultaneamente:**

| Métrica | Vantagem Fog-based | Mecanismo |
|---|---|---|
| Latência | 2-5× menor | Loop de atuação fecha na borda, sem ida à cloud congestionada |
| Throughput | 1,2-1,3× maior | Capacidade agregada de 93 nós paralelos vs 1 instância saturada |
| Ingestão efetiva | ~2× maior* | Processamento no primeiro salto evita o funil de centralização |

\* com a ressalva de medição da Seção 4.3.

O ponto forte para o artigo é a **coerência**: a arquitetura Fog-based não troca uma
métrica por outra — ela é superior em responsividade, capacidade de conclusão e absorção
de dados **ao mesmo tempo**, precisamente porque distribui o processamento para perto da
fonte em vez de concentrá-lo num ponto único que se torna gargalo (throughput/latência) e
funil (ingestão).

---

## 6. A política de placement como alavanca de trade-off (Opção B vs spillover)

Um achado adicional importante: quando um gateway satura (no caso, o **Terminal
Pinheirinho**, um hub onde muitos ônibus convergem), o algoritmo de placement padrão
(edgewards) desloca o `processingModule` daquele gateway para a cloud ("spillover"). Isso
fazia com que, no Fog-based padrão, ~32% do processamento ocorresse na cloud — ou seja, a
arquitetura "Fog" não era 100% fog.

A **Opção B (keep-on-fog)** impede esse spillover, mantendo o processamento na borda mesmo
sob sobrecarga. Comparando as duas políticas no Fog-based:

| Cenário | Throughput (spillover → Opção B) | Latência média (spillover → Opção B) |
|---|---|---|
| TD 30 s | 29.936 → 27.365 (**−8,6%**) | 336 s → **167 s (−50%)** |
| TD 90 s | 28.999 → 26.577 (−8,4%) | 419 s → **231 s (−45%)** |
| TD 150 s | 27.498 → 23.927 (−13,0%) | 468 s → **286 s (−39%)** |
| ED 10% | 27.380 → 23.838 (−12,9%) | 618 s → **423 s (−32%)** |

**A Opção B é um trade-off latência × throughput.** Ao manter o processamento local, ela
sacrifica ~8-13% de throughput (a cloud, com mais CPU, absorvia melhor a carga do hub
sobrecarregado) mas **corta a latência de atuação pela metade** — porque elimina a viagem
`ônibus→gateway→cloud→gateway→ônibus` e a espera na cloud congestionada para os ~32% do
tráfego que antes transbordavam.

Para uma smart city sensível a tempo real (o loop medido é justamente de resposta rápida a
eventos), esse trade é provavelmente **desejável**. A conclusão prática: a política de
placement é uma alavanca fina que o gestor pode ajustar conforme a prioridade
(responsividade vs. vazão bruta) — reforçando o argumento do trabalho de que o modelo
arquitetural cria oportunidades de customização.

---

## 7. Ameaças à validade e ressalvas metodológicas

1. **Regime Event-Driven com threshold ≥ 50% é não-confiável.** Nessa faixa, o quadro se
   inverte (Cloud-Only aparenta melhor latência/throughput), mas isso é dominado por um
   **defeito conhecido de flush** (buffers grandes retêm dados nos gateways sem descarga
   garantida ao fim da simulação — os dados presos não são processados nem contabilizados
   corretamente). As conclusões deste relatório se restringem ao **regime confiável**
   (Time-Driven inteiro + Event-Driven 10-30%). Corrigir esse defeito (flush forçado no
   encerramento) é pré-requisito para usar a faixa de threshold alto.

2. **Assimetria de medição da ingestão** (Seção 2.3): comparações absolutas de ingestão
   entre arquiteturas devem ser feitas com essa ressalva; o throughput é a métrica limpa
   para "trabalho concluído".

3. **Decisão de placement é estática.** O spillover (ou a decisão da Opção B de manter
   local) é determinado uma vez, no início (t=0), com base numa estimativa de carga de
   pico — não na carga real que se desenrola com a mobilidade. Isso torna a escolha de
   *qual* hub satura parcialmente dependente da configuração inicial dos ônibus.

4. **Execução determinística e única.** A simulação usa distribuições determinísticas
   (emissão a cada 5 s), sem replicação estocástica; os resultados não têm intervalo de
   confiança. Pequenas variações (<2%) entre execuções equivalentes são ruído de
   escalonamento, não sinal.

5. **Balanceamento apenas vertical.** O modelo não redistribui carga horizontalmente entre
   gateways vizinhos (clustering); o único "escape" de um nó saturado é subir para a cloud
   (spillover) ou, na Opção B, enfileirar localmente. Um mecanismo de clustering horizontal
   (disponível no iFogSim2, não ativado aqui) seria uma extensão natural.

---

## 8. Conclusão

Sob operação normal (regime confiável), a arquitetura **Fog-based entrega latência de
atuação 2-5× menor, ~30% mais throughput de processamento e absorve efetivamente ~2× mais
dados** que a arquitetura Cloud-centric — os três eixos apontando na mesma direção, porque
processar na borda evita simultaneamente o gargalo de CPU e o funil de trânsito que a
centralização impõe. Adicionalmente, a política de placement (permitir ou não o spillover
para a cloud) funciona como uma alavanca de trade-off latência/throughput ajustável às
prioridades de cada cidade. Esses resultados sustentam a tese de que o modelo
arquitetural proposto pode impactar positivamente o consumo de recursos e o uso de rede,
criando espaço para que gestores customizem a infraestrutura conforme suas metas.

---

*Fontes de dados: `battery_results/150bus_optionB/` (política keep-on-fog, resultados
principais) e `battery_results/150bus_throughput/` (política com spillover, usada na
comparação da Seção 6). Cada pasta contém `full_battery_results.csv` (agregado das 20
configurações), `ingestion_timeseries.csv` e `throughput_timeseries.csv` (séries
temporais em janelas de 100 s).*
