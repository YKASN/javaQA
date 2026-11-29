import type { Tool, UIToolInvocation } from 'ai'
type Condition = { text: string; icon: string }
interface Weather { location: string; temperature: number; temperatureHigh: number; temperatureLow: number; condition: Condition; humidity: number; windSpeed: number; dailyForecast: { day: string; high: number; low: number; condition: Condition }[] }
interface Chart { title: string; data: Record<string, string | number>[]; xKey: string; series: { key: string; name: string; color: string }[]; xLabel?: string; yLabel?: string }
export type WeatherUIToolInvocation = UIToolInvocation<Tool<{ location: string }, Weather>>
export type ChartUIToolInvocation = UIToolInvocation<Tool<Chart, Chart>>
